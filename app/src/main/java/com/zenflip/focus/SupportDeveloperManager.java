package com.zenflip.focus;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Anti-Cheat Server-Verified "Support Developer" Engine for ZenFlip:
 * - Flexible amount input: any integer from ₹10 to ₹100 INR (plus 3 quick presets: ₹10, ₹50, ₹100).
 * - Tiered hide duration strictly calculated from the ACTUALLY RECEIVED verified amount:
 *     * ₹10 to ₹50  -> 5 months  (150 days)
 *     * ₹51 to ₹89  -> 8 months  (240 days; covers ₹60–₹80 tier)
 *     * ₹90 to ₹100 -> 1.5 years (548 days / 18 months)
 * - ZERO client read/write access to `payment_receipts`: clients cannot browse or steal another
 *   user's receipt. Clients only register their own owner-bound `pending_support_intents/{refCode}`
 *   and listen exclusively to their own private `users/{auth.uid}/verified_support` node (admin-write only).
 * - UPI ID is injected at build time via `BuildConfig.DEVELOPER_UPI_ID` (never hardcoded in public source).
 * - NEVER checks the server on normal app opens: once verified, `isSupportHiddenByPayment()` is a
 *   pure instant local timestamp check (`now < verifiedSupportUntilMillis`).
 */
public class SupportDeveloperManager {

    /** Flexible support amount bounds (any integer INR between 10 and 100 inclusive). */
    public static final int MIN_SUPPORT_AMOUNT_INR = 10;
    public static final int MAX_SUPPORT_AMOUNT_INR = 100;
    public static final int DEFAULT_SUPPORT_AMOUNT_INR = 10;

    /**
     * Cumulative active foreground usage threshold before auto-prompting (between 2 and 3 hours).
     * Default: 2.5 hours (150 minutes).
     */
    public static final long USAGE_PROMPT_THRESHOLD_MS = 150L * 60L * 1000L;

    /** Tiered hide durations after verified receipt. */
    public static final long HIDE_TIER_10_TO_50_MS = 5L * 30L * 24L * 60L * 60L * 1000L;   // 5 months (150 days)
    public static final long HIDE_TIER_60_TO_80_MS = 8L * 30L * 24L * 60L * 60L * 1000L;   // 8 months (240 days)
    public static final long HIDE_TIER_90_TO_100_MS = 548L * 24L * 60L * 60L * 1000L;      // 1.5 years (~18 months)

    /** Payee display name passed to UPI apps. */
    public static final String DEVELOPER_PAYEE_NAME = "Rudra Pratap";

    /** Public developer links & bug report email (personal email is NEVER stored in the app). */
    public static final String DEVELOPER_GITHUB_URL = "https://github.com/rudra94225";
    public static final String DEVELOPER_INSTAGRAM_HANDLE = "dev_rudra94225";
    public static final String DEVELOPER_BUG_REPORT_EMAIL = "rudradev94225@gmail.com";

    /**
     * Active verification window for a single initiated payment session (30 minutes).
     * Does NOT block retries: tapping Pay again immediately starts a fresh session.
     */
    public static final long PENDING_VERIFY_WINDOW_MS = 30L * 60L * 1000L;
    private static final long RECEIPT_CLOCK_SKEW_GRACE_MS = 90_000L;
    private static final long FOREGROUND_CHECKPOINT_MS = 30_000L;
    private static final String REF_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    public interface PromptEligibilityCallback {
        boolean canShowSupportPromptNow();
        void onShowSupportPrompt();
    }

    public interface VerificationListener {
        void onWaitingForReceipt(String refCode, int expectedAmountInr);
        void onPaymentVerified(int verifiedAmountInr, String durationLabel);
        void onVerificationStatus(String statusMessage);
        void onVerificationTimedOut();
    }

    private final PrefsManager prefs;
    private final CloudSyncManager cloudSync;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SecureRandom secureRandom = new SecureRandom();

    private boolean isForeground = false;
    private long foregroundStartElapsedMs = 0L;
    private PromptEligibilityCallback eligibilityCallback;

    // Short-lived one-time verification listener state (ONLY listens to private users/{auth.uid}/verified_support)
    private DatabaseReference activeUserVerifiedRef;
    private ValueEventListener activeUserVerifiedListener;
    private VerificationListener activeUiListener;
    private boolean verificationActive = false;

    private final Runnable checkpointRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isForeground) return;
            flushForegroundElapsed();
            checkAndTriggerPromptIfEligible();
            handler.postDelayed(this, FOREGROUND_CHECKPOINT_MS);
        }
    };

    private final Runnable verificationTimeoutRunnable = () -> {
        if (!verificationActive) return;
        VerificationListener cb = activeUiListener;
        stopPaymentVerification(true);
        if (cb != null) {
            cb.onVerificationTimedOut();
        }
    };

    public SupportDeveloperManager(Context context) {
        Context appCtx = context.getApplicationContext();
        this.prefs = new PrefsManager(appCtx);
        this.cloudSync = CloudSyncManager.getInstance(appCtx);
        this.prefs.migrateLegacyUnverifiedSupportOnce();
    }

    public void setEligibilityCallback(PromptEligibilityCallback callback) {
        this.eligibilityCallback = callback;
    }

    /**
     * Returns the build-time injected UPI ID (from GitHub Actions / local env DEVELOPER_UPI_ID),
     * or empty string when built from public source without secrets.
     */
    public static String getConfiguredUpiId() {
        String id = BuildConfig.DEVELOPER_UPI_ID;
        return id == null ? "" : id.trim();
    }

    public static boolean isValidAmountInr(int amount) {
        return amount >= MIN_SUPPORT_AMOUNT_INR && amount <= MAX_SUPPORT_AMOUNT_INR;
    }

    public static int sanitizeAmountInr(int rawAmount) {
        return Math.max(MIN_SUPPORT_AMOUNT_INR, Math.min(MAX_SUPPORT_AMOUNT_INR, rawAmount));
    }

    /**
     * Tiered hide duration strictly based on the actually verified amount received:
     * - ₹10 to ₹50  -> 5 months
     * - ₹51 to ₹89  -> 8 months (covers ₹60–₹80)
     * - ₹90 to ₹100 -> 1.5 years
     */
    public static long computeHideDurationMillis(int verifiedAmountInr) {
        if (verifiedAmountInr >= 90) {
            return HIDE_TIER_90_TO_100_MS;
        }
        if (verifiedAmountInr > 50) {
            return HIDE_TIER_60_TO_80_MS;
        }
        return HIDE_TIER_10_TO_50_MS;
    }

    public static String getTierLabelForAmount(int amountInr) {
        if (amountInr >= 90) {
            return "1.5 years";
        }
        if (amountInr > 50) {
            return "8 months";
        }
        return "5 months";
    }

    /**
     * Pure local check (ZERO network calls on app open!).
     * Returns true ONLY if a server-verified receipt granted an active hide window.
     */
    public static boolean isSupportHiddenByPayment(PrefsManager prefs) {
        if (prefs == null) return false;
        prefs.migrateLegacyUnverifiedSupportOnce();
        long verifiedUntil = prefs.getVerifiedSupportUntilMillis();
        return verifiedUntil > 0L && System.currentTimeMillis() < verifiedUntil;
    }

    public boolean isSupportHiddenByPayment() {
        return isSupportHiddenByPayment(prefs);
    }

    public boolean hasActivePendingPaymentSession() {
        if (isSupportHiddenByPayment()) {
            prefs.clearPendingPaymentSession();
            return false;
        }
        String ref = prefs.getPendingPaymentRef();
        long startMs = prefs.getPendingPaymentStartMillis();
        if (ref.isEmpty() || startMs <= 0L) return false;
        long elapsed = System.currentTimeMillis() - startMs;
        if (elapsed < 0L || elapsed > PENDING_VERIFY_WINDOW_MS) {
            prefs.clearPendingPaymentSession();
            return false;
        }
        return true;
    }

    public long getCumulativeForegroundUsageMs() {
        long stored = prefs.getCumulativeForegroundUsageMs();
        if (isForeground && foregroundStartElapsedMs > 0L) {
            long liveDelta = Math.max(0L, SystemClock.elapsedRealtime() - foregroundStartElapsedMs);
            return stored + Math.min(liveDelta, 30L * 60L * 1000L);
        }
        return stored;
    }

    public void onActivityResumed() {
        if (isForeground) return;
        isForeground = true;
        foregroundStartElapsedMs = SystemClock.elapsedRealtime();

        handler.removeCallbacks(checkpointRunnable);
        handler.postDelayed(() -> {
            if (isForeground) {
                flushForegroundElapsed();
                checkAndTriggerPromptIfEligible();
            }
        }, 4000L);
        handler.postDelayed(checkpointRunnable, FOREGROUND_CHECKPOINT_MS);
    }

    public void onActivityPaused() {
        if (!isForeground) return;
        flushForegroundElapsed();
        isForeground = false;
        foregroundStartElapsedMs = 0L;
        handler.removeCallbacks(checkpointRunnable);
    }

    private void flushForegroundElapsed() {
        if (!isForeground || foregroundStartElapsedMs <= 0L) return;
        long now = SystemClock.elapsedRealtime();
        long delta = now - foregroundStartElapsedMs;
        if (delta > 0L) {
            long clamped = Math.min(delta, 30L * 60L * 1000L);
            prefs.addCumulativeForegroundUsageMs(clamped);
            foregroundStartElapsedMs = now;
        }
    }

    public void checkAndTriggerPromptIfEligible() {
        if (eligibilityCallback == null) return;
        if (isSupportHiddenByPayment()) return;
        if (prefs.isSupportPromptDismissed()) return;
        if (getCumulativeForegroundUsageMs() < USAGE_PROMPT_THRESHOLD_MS) return;

        if (eligibilityCallback.canShowSupportPromptNow()) {
            eligibilityCallback.onShowSupportPrompt();
        }
    }

    public void markPromptDeclinedPermanently() {
        prefs.setSupportPromptDismissed(true);
    }

    private String generateReferenceCode() {
        StringBuilder sb = new StringBuilder("ZF");
        for (int i = 0; i < 4; i++) {
            sb.append(REF_ALPHABET.charAt(secureRandom.nextInt(REF_ALPHABET.length())));
        }
        return sb.toString();
    }

    /**
     * Initiates a fresh 30-minute one-time payment verification session for any amount in [₹10, ₹100],
     * immediately replacing any earlier failed/incomplete attempt so retries never wait.
     */
    public String beginOneTimePaymentAndLaunchUpi(Activity activity,
                                                  int selectedAmountInr,
                                                  boolean launchUpiApp,
                                                  @Nullable VerificationListener listener) {
        int amount = sanitizeAmountInr(selectedAmountInr);
        String refCode = generateReferenceCode();
        long startedAtMs = System.currentTimeMillis();

        prefs.savePendingPaymentSession(refCode, amount, startedAtMs);
        attachOneTimeVerifiedSupportListener(refCode, amount, startedAtMs, listener);

        if (launchUpiApp && activity != null) {
            launchUpiPaymentIntent(activity, amount, refCode);
        }
        return refCode;
    }

    /**
     * Resumes an already-initiated (<30 min old) payment check once when returning from the UPI app
     * or reopening ZenFlip while the server-side Apps Script completes. Never runs on normal opens.
     */
    public void resumePendingPaymentVerificationIfAny(@Nullable VerificationListener listener) {
        if (!hasActivePendingPaymentSession()) return;
        String ref = prefs.getPendingPaymentRef();
        int amt = prefs.getPendingPaymentAmount();
        long startMs = prefs.getPendingPaymentStartMillis();
        attachOneTimeVerifiedSupportListener(ref, amt, startMs, listener);
    }

    private void attachOneTimeVerifiedSupportListener(String refCode,
                                                      int expectedAmountInr,
                                                      long startedAtMs,
                                                      @Nullable VerificationListener listener) {
        detachFirebaseListenersOnly();
        activeUiListener = listener;
        verificationActive = true;

        long remainingWindowMs = Math.max(15_000L, (startedAtMs + PENDING_VERIFY_WINDOW_MS) - System.currentTimeMillis());
        handler.removeCallbacks(verificationTimeoutRunnable);
        handler.postDelayed(verificationTimeoutRunnable, remainingWindowMs);

        if (listener != null) {
            listener.onWaitingForReceipt(refCode, expectedAmountInr);
        }

        cloudSync.withAuthenticatedDatabase(new CloudSyncManager.OnDatabaseReadyCallback() {
            @Override
            public void onReady(FirebaseDatabase database, String authUid) {
                if (!verificationActive) return;
                if (authUid == null || authUid.isEmpty()) {
                    if (activeUiListener != null) {
                        activeUiListener.onVerificationStatus("Sign in with your profile first to verify payment.");
                    }
                    return;
                }

                // Register owner-bound pending intent for server-side Apps Script matching
                try {
                    Map<String, Object> intentPayload = new HashMap<>();
                    intentPayload.put("ownerUid", authUid);
                    intentPayload.put("username", prefs.getUserNickname());
                    intentPayload.put("amountInr", expectedAmountInr);
                    intentPayload.put("createdAtMillis", startedAtMs);
                    database.getReference("pending_support_intents")
                            .child(refCode)
                            .setValue(intentPayload);
                } catch (Exception ignored) {
                }

                // Listen EXCLUSIVELY to this user's own server-written `users/{auth.uid}/verified_support`
                activeUserVerifiedRef = database.getReference("users")
                        .child(authUid)
                        .child("verified_support");
                activeUserVerifiedListener = new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (!verificationActive || !snapshot.exists()) return;
                        long untilMs = readLongSafe(snapshot.child("verifiedUntilMillis").getValue(), 0L);
                        int amt = (int) readLongSafe(snapshot.child("amountInr").getValue(), expectedAmountInr);
                        long receivedAt = readLongSafe(snapshot.child("receivedAtMillis").getValue(), 0L);
                        String receiptId = snapshot.child("receiptId").getValue(String.class);
                        long now = System.currentTimeMillis();

                        if (amt >= MIN_SUPPORT_AMOUNT_INR && untilMs > now) {
                            completeVerifiedPayment(amt, untilMs, receiptId != null ? receiptId : "server_verified");
                        } else if (amt >= MIN_SUPPORT_AMOUNT_INR
                                && receivedAt >= (startedAtMs - RECEIPT_CLOCK_SKEW_GRACE_MS)) {
                            long computedUntil = receivedAt + computeHideDurationMillis(amt);
                            if (computedUntil > now) {
                                completeVerifiedPayment(amt, computedUntil, receiptId != null ? receiptId : "server_verified");
                            }
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        if (verificationActive && activeUiListener != null) {
                            activeUiListener.onVerificationStatus("Waiting for payment confirmation...");
                        }
                    }
                };
                activeUserVerifiedRef.addValueEventListener(activeUserVerifiedListener);
            }

            @Override
            public void onUnavailable(String reason) {
                if (verificationActive && activeUiListener != null) {
                    activeUiListener.onVerificationStatus(reason);
                }
            }
        });
    }

    private void completeVerifiedPayment(int verifiedAmountInr, long hideUntilMillis, String receiptId) {
        prefs.saveVerifiedSupport(verifiedAmountInr, hideUntilMillis, receiptId);
        VerificationListener cb = activeUiListener;
        stopPaymentVerification(true);
        String durationLabel = getTierLabelForAmount(verifiedAmountInr);
        if (cb != null) {
            handler.post(() -> cb.onPaymentVerified(verifiedAmountInr, durationLabel));
        }
    }

    public void stopPaymentVerification(boolean clearPendingSession) {
        verificationActive = false;
        activeUiListener = null;
        handler.removeCallbacks(verificationTimeoutRunnable);
        detachFirebaseListenersOnly();
        if (clearPendingSession) {
            prefs.clearPendingPaymentSession();
        }
    }

    private void detachFirebaseListenersOnly() {
        if (activeUserVerifiedRef != null && activeUserVerifiedListener != null) {
            try {
                activeUserVerifiedRef.removeEventListener(activeUserVerifiedListener);
            } catch (Exception ignored) {
            }
        }
        activeUserVerifiedRef = null;
        activeUserVerifiedListener = null;
    }

    /**
     * Redirects directly to the user's UPI payment app (or multi-app chooser if 2+ UPI apps exist)
     * with exact amount (₹10–₹100), build-injected UPI ID, payee name, and unique refCode pre-filled.
     */
    public boolean launchUpiPaymentIntent(Activity activity, int selectedAmountInr, String refCode) {
        if (activity == null) return false;
        int amount = sanitizeAmountInr(selectedAmountInr);
        String upiId = getConfiguredUpiId();
        if (upiId.isEmpty()) {
            Toast.makeText(activity,
                    "Scan the UPI QR code below to pay ₹" + amount + ".",
                    Toast.LENGTH_LONG).show();
            return false;
        }

        String note = (refCode != null && !refCode.isEmpty())
                ? (refCode + " ZenFlip Support")
                : "Support ZenFlip Developer";

        Uri upiUri = new Uri.Builder()
                .scheme("upi")
                .authority("pay")
                .appendQueryParameter("pa", upiId)
                .appendQueryParameter("pn", DEVELOPER_PAYEE_NAME)
                .appendQueryParameter("am", String.valueOf(amount))
                .appendQueryParameter("cu", "INR")
                .appendQueryParameter("tn", note)
                .build();

        Intent upiIntent = new Intent(Intent.ACTION_VIEW, upiUri);
        PackageManager pm = activity.getPackageManager();
        List<ResolveInfo> handlers = pm.queryIntentActivities(upiIntent, PackageManager.MATCH_DEFAULT_ONLY);

        try {
            if (handlers == null || handlers.isEmpty()) {
                Toast.makeText(activity,
                        "No UPI app found. Scan the QR code to pay ₹" + amount + ".",
                        Toast.LENGTH_LONG).show();
                return false;
            }
            if (handlers.size() == 1 && handlers.get(0).activityInfo != null) {
                upiIntent.setPackage(handlers.get(0).activityInfo.packageName);
                activity.startActivity(upiIntent);
                return true;
            }
            Intent chooser = Intent.createChooser(upiIntent, "Choose UPI app to pay ₹" + amount);
            activity.startActivity(chooser);
            return true;
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity,
                    "No UPI app found. Scan the QR code to pay ₹" + amount + ".",
                    Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** Opens developer's GitHub profile cleanly. */
    public static void openDeveloperGitHub(Activity activity) {
        if (activity == null) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(DEVELOPER_GITHUB_URL));
            activity.startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(activity, "Could not open GitHub link.", Toast.LENGTH_SHORT).show();
        }
    }

    /** Opens developer's Instagram profile directly in Instagram app (or browser fallback). */
    public static void openDeveloperInstagram(Activity activity) {
        if (activity == null) return;
        Uri appUri = Uri.parse("https://instagram.com/_u/" + DEVELOPER_INSTAGRAM_HANDLE);
        Intent igApp = new Intent(Intent.ACTION_VIEW, appUri);
        igApp.setPackage("com.instagram.android");
        try {
            activity.startActivity(igApp);
        } catch (Exception e) {
            try {
                Uri webUri = Uri.parse("https://www.instagram.com/" + DEVELOPER_INSTAGRAM_HANDLE + "/");
                activity.startActivity(new Intent(Intent.ACTION_VIEW, webUri));
            } catch (Exception ex) {
                Toast.makeText(activity, "Could not open Instagram profile.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    /**
     * Redirects user directly to Gmail (or email app fallback) pre-addressed to rudradev94225@gmail.com
     * with app version and device info pre-filled for fast bug reports.
     */
    public static void openBugReportEmail(Activity activity) {
        if (activity == null) return;
        String versionName = "5.2.2";
        try {
            PackageInfo pi = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) {
                versionName = pi.versionName;
            }
        } catch (Exception ignored) {
        }

        String subject = "ZenFlip Bug Report (v" + versionName + ")";
        String body = "Describe the issue you faced:\n\n\n"
                + "--- Device Info ---\n"
                + "App Version: " + versionName + "\n"
                + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n";

        Intent gmailIntent = new Intent(Intent.ACTION_SENDTO);
        gmailIntent.setData(Uri.parse("mailto:"));
        gmailIntent.setPackage("com.google.android.gm");
        gmailIntent.putExtra(Intent.EXTRA_EMAIL, new String[]{DEVELOPER_BUG_REPORT_EMAIL});
        gmailIntent.putExtra(Intent.EXTRA_SUBJECT, subject);
        gmailIntent.putExtra(Intent.EXTRA_TEXT, body);

        try {
            activity.startActivity(gmailIntent);
            return;
        } catch (Exception ignored) {
        }

        Intent fallback = new Intent(Intent.ACTION_SENDTO);
        fallback.setData(Uri.parse("mailto:" + Uri.encode(DEVELOPER_BUG_REPORT_EMAIL)
                + "?subject=" + Uri.encode(subject)
                + "&body=" + Uri.encode(body)));
        try {
            activity.startActivity(Intent.createChooser(fallback, "Report a Bug via Email"));
        } catch (Exception e) {
            Toast.makeText(activity, "Email bug reports to " + DEVELOPER_BUG_REPORT_EMAIL, Toast.LENGTH_LONG).show();
        }
    }

    private long readLongSafe(Object raw, long fallback) {
        if (raw instanceof Number) return ((Number) raw).longValue();
        if (raw instanceof String) {
            try {
                return Long.parseLong(((String) raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }
}
