package com.zenflip.focus;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Singleton Offline-First Cloud Sync Engine for ZenFlip v5.1.0:
 * - Enforces global case-insensitive username uniqueness across all users & built-in bots via
 *   atomic Firebase RTDB transactions on `usernames/{usernameKey}`
 * - Zero email exposure: plaintext emails are NEVER written to Firebase RTDB and NEVER shown to
 *   any other user (only SHA-256 accountKey is used in the cloud)
 * - Uses `NET_CAPABILITY_INTERNET` + `/.info/connected` for reliable LTE & custom ROM connectivity
 * - Uses server-first `.get()` on login / Clear Data so existing cloud progress restores before writes
 */
public class CloudSyncManager {

    public enum SyncState {
        SYNCED,
        SYNCING,
        OFFLINE,
        ERROR,
        UNCONFIGURED
    }

    public interface SyncObserver {
        void onCloudDataUpdated(List<ChallengerEntry> realUsers, SyncState state, String statusText);
    }

    public interface OnDatabaseReadyCallback {
        void onReady(FirebaseDatabase database, String accountKey);
        void onUnavailable(String reason);
    }

    public interface OnAccountActionResult {
        void onResult(boolean success, boolean usernameTaken, String message);
    }

    private interface OnClaimResult {
        void onDone(boolean claimed, boolean takenByOther, String errorMsg);
    }

    private static final String RUNTIME_APP_NAME = "zenflip_runtime_fb";
    private static final AtomicBoolean PERSISTENCE_CONFIGURED = new AtomicBoolean(false);
    private static volatile CloudSyncManager instance;

    private final Context context;
    private final PrefsManager prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<SyncObserver> observers = new CopyOnWriteArraySet<>();

    private FirebaseApp firebaseApp;
    private FirebaseAuth firebaseAuth;
    private FirebaseDatabase firebaseDb;

    private DatabaseReference connectedRef;
    private ValueEventListener connectedListener;

    private DatabaseReference challengersRef;
    private ValueEventListener challengersListener;

    private DatabaseReference userDailyRef;
    private ValueEventListener userDailyListener;

    private DatabaseReference userProfileRef;
    private ValueEventListener userProfileListener;

    private DatabaseReference userSettingsRef;
    private ValueEventListener userSettingsListener;

    private String attachedAccountKey = "";
    private String attachedDateKey = "";

    private final List<ChallengerEntry> latestRealUsers = new ArrayList<>();
    private final AtomicBoolean deltaTxInFlight = new AtomicBoolean(false);
    private final AtomicBoolean initialPullInFlight = new AtomicBoolean(false);

    private final Object authLock = new Object();
    private boolean authInFlight = false;
    private final List<Runnable> pendingAuthSuccess = new ArrayList<>();
    private final List<Runnable> pendingAuthFailure = new ArrayList<>();

    private volatile boolean hasNetworkTransport = false;
    private volatile boolean firebaseSocketConnected = false;
    private volatile String lastSyncError = "";
    private volatile SyncState currentSyncState = SyncState.OFFLINE;
    private int consecutiveRetryCount = 0;

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

        private final Runnable retrySyncRunnable = this::runRetrySync;

    private void runRetrySync() {
        if (prefs != null && prefs.hasUserEmail() && hasAnyInternetTransport()) {
            syncNow(prefs.isSessionRunning(), false);
        }
    }

    public static CloudSyncManager getInstance(Context context) {
        if (instance == null) {
            synchronized (CloudSyncManager.class) {
                if (instance == null) {
                    instance = new CloudSyncManager(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private CloudSyncManager(Context appContext) {
        this.context = appContext;
        this.prefs = new PrefsManager(appContext);
        loadCachedRealUsers();
        initNetworkMonitor();
        tryInitFirebase();
        refreshSyncStateInternal();
    }

    // ==================== CONNECTIVITY AUTO-RECONNECT ====================

    private void initNetworkMonitor() {
        try {
            connectivityManager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            hasNetworkTransport = queryHasInternetTransport();
            if (connectivityManager == null) return;

            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();

            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    hasNetworkTransport = true;
                    consecutiveRetryCount = 0;
                    mainHandler.post(() -> {
                        if (firebaseDb != null) {
                            try {
                                firebaseDb.goOnline();
                            } catch (Exception ignored) {
                            }
                        }
                        refreshSyncStateInternal();
                        if (prefs.hasUserEmail()) {
                            syncNow(prefs.isSessionRunning(), false);
                        }
                    });
                }

                @Override
                public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                    boolean hasNet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                    boolean becameAvailable = hasNet && !hasNetworkTransport;
                    hasNetworkTransport = hasNet;
                    if (becameAvailable && prefs.hasUserEmail()) {
                        mainHandler.post(() -> {
                            if (firebaseDb != null) {
                                try {
                                    firebaseDb.goOnline();
                                } catch (Exception ignored) {
                                }
                            }
                            syncNow(prefs.isSessionRunning(), false);
                        });
                    }
                }

                @Override
                public void onLost(@NonNull Network network) {
                    hasNetworkTransport = queryHasInternetTransport();
                    if (!hasNetworkTransport) {
                        firebaseSocketConnected = false;
                    }
                    mainHandler.post(CloudSyncManager.this::refreshSyncStateInternal);
                }
            };
            connectivityManager.registerNetworkCallback(req, networkCallback);
        } catch (Exception ignored) {
            hasNetworkTransport = queryHasInternetTransport();
        }
    }

    @SuppressWarnings("deprecation")
    private boolean queryHasInternetTransport() {
        try {
            if (connectivityManager == null) return true;
            Network active = connectivityManager.getActiveNetwork();
            if (active != null) {
                NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(active);
                if (caps != null) {
                    boolean hasTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                            || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                            || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                    if (hasTransport && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        return true;
                    }
                }
            }
            NetworkInfo info = connectivityManager.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    public boolean hasAnyInternetTransport() {
        hasNetworkTransport = queryHasInternetTransport();
        return hasNetworkTransport || firebaseSocketConnected;
    }

    // ==================== FIREBASE INITIALIZATION + /.info/connected ====================

    public synchronized boolean tryInitFirebase() {
        if (firebaseDb != null && firebaseAuth != null) {
            attachConnectionStateMonitor();
            return true;
        }

        try {
            List<FirebaseApp> apps = FirebaseApp.getApps(context);
            if (!apps.isEmpty()) {
                firebaseApp = FirebaseApp.getInstance();
                firebaseAuth = FirebaseAuth.getInstance(firebaseApp);
                String manualUrl = prefs.getFirebaseDbUrl();
                firebaseDb = manualUrl.isEmpty()
                        ? FirebaseDatabase.getInstance(firebaseApp)
                        : FirebaseDatabase.getInstance(firebaseApp, manualUrl);
                enablePersistenceSafely(firebaseDb);
                firebaseDb.goOnline();
                attachConnectionStateMonitor();
                return true;
            }
        } catch (Exception ignored) {
        }

        String dbUrl = prefs.getFirebaseDbUrl();
        String apiKey = prefs.getFirebaseApiKey();
        if (dbUrl.isEmpty() || apiKey.isEmpty()) {
            return false;
        }

        try {
            for (FirebaseApp app : FirebaseApp.getApps(context)) {
                if (RUNTIME_APP_NAME.equals(app.getName())) {
                    firebaseApp = app;
                    break;
                }
            }
            if (firebaseApp == null) {
                String projectId = deriveProjectId(dbUrl);
                FirebaseOptions options = new FirebaseOptions.Builder()
                        .setApiKey(apiKey)
                        .setApplicationId("1:000000000000:android:zenflipfocus0000")
                        .setDatabaseUrl(dbUrl)
                        .setProjectId(projectId)
                        .build();
                firebaseApp = FirebaseApp.initializeApp(context, options, RUNTIME_APP_NAME);
            }
            firebaseAuth = FirebaseAuth.getInstance(firebaseApp);
            firebaseDb = FirebaseDatabase.getInstance(firebaseApp, dbUrl);
            enablePersistenceSafely(firebaseDb);
            firebaseDb.goOnline();
            attachConnectionStateMonitor();
            return true;
        } catch (Exception e) {
            lastSyncError = "Firebase init failed: " + safeMsg(e);
            return false;
        }
    }

    private synchronized void attachConnectionStateMonitor() {
        if (firebaseDb == null || connectedListener != null) return;
        try {
            connectedRef = firebaseDb.getReference(".info/connected");
            connectedListener = new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    boolean connected = Boolean.TRUE.equals(snapshot.getValue(Boolean.class));
                    firebaseSocketConnected = connected;
                    if (connected) {
                        hasNetworkTransport = true;
                        consecutiveRetryCount = 0;
                        if (lastSyncError.startsWith("Network") || lastSyncError.startsWith("Timeout")) {
                            lastSyncError = "";
                        }
                        if (prefs.hasUserEmail()) {
                            mainHandler.post(() -> syncNow(prefs.isSessionRunning(), false));
                        }
                    }
                    refreshSyncStateInternal();
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                }
            };
            connectedRef.addValueEventListener(connectedListener);
        } catch (Exception ignored) {
        }
    }

    private void enablePersistenceSafely(FirebaseDatabase db) {
        if (db == null) return;
        if (PERSISTENCE_CONFIGURED.compareAndSet(false, true)) {
            try {
                db.setPersistenceEnabled(true);
            } catch (Exception ignored) {
            }
        }
    }

    public synchronized void reconfigureManualFirebase(String dbUrl, String apiKey) {
        prefs.setFirebaseManualConfig(dbUrl, apiKey);
        detachAllListeners();
        if (connectedRef != null && connectedListener != null) {
            connectedRef.removeEventListener(connectedListener);
        }
        connectedListener = null;
        firebaseDb = null;
        firebaseAuth = null;
        firebaseSocketConnected = false;
        lastSyncError = "";
        consecutiveRetryCount = 0;
        tryInitFirebase();
        refreshSyncStateInternal();
        if (prefs.hasUserEmail()) {
            syncNow(prefs.isSessionRunning(), true);
        }
    }

    private String deriveProjectId(String dbUrl) {
        String clean = dbUrl.replace("https://", "").replace("http://", "");
        int dot = clean.indexOf('.');
        String host = dot > 0 ? clean.substring(0, dot) : clean;
        host = host.replace("-default-rtdb", "");
        return host.isEmpty() ? "zenflip-focus" : host;
    }

    private String getCurrentAuthUid() {
        if (firebaseAuth == null) return "";
        FirebaseUser u = firebaseAuth.getCurrentUser();
        return u != null && u.getUid() != null ? u.getUid() : "";
    }

    // ==================== OBSERVERS & PRIVACY-SAFE SYNC STATUS ====================

    public void addObserver(SyncObserver observer) {
        if (observer == null) return;
        observers.add(observer);
        loadCachedRealUsers();
        notifyObservers();
        if (prefs.hasUserEmail()) {
            syncNow(prefs.isSessionRunning(), false);
        }
    }

    public void removeObserver(SyncObserver observer) {
        if (observer != null) observers.remove(observer);
    }

    public SyncState getSyncState() {
        return currentSyncState;
    }

    public String getLastSyncError() {
        return lastSyncError;
    }

    /**
     * Privacy-safe status text for the public-facing RANK screen (shows @username, NEVER exposes email).
     */
    public String getFormattedSyncStatus() {
        String handle = "@" + prefs.getUserNickname();
        long pending = prefs.getUnsyncedDeltaSeconds();

        if (!tryInitFirebase()) {
            return "Cloud Setup Needed  •  " + handle + "  •  Tap MY ID → Cloud Sync";
        }
        if (currentSyncState == SyncState.ERROR && !lastSyncError.isEmpty()) {
            String pendTag = pending > 0L ? (" (+" + UsageStatsHelper.formatSecondsCompact(pending) + ")") : "";
            return lastSyncError + pendTag + "  •  Tap to retry";
        }
        if (currentSyncState == SyncState.SYNCING) {
            String pendTag = pending > 0L ? (" (+" + UsageStatsHelper.formatSecondsCompact(pending) + ")") : "";
            return "Syncing" + pendTag + "...  •  " + handle;
        }
        if (currentSyncState == SyncState.SYNCED) {
            return "Cloud Synced  •  " + handle;
        }
        if (pending > 0L) {
            return "Offline  •  Pending sync (+" + UsageStatsHelper.formatSecondsCompact(pending) + ")";
        }
        if (prefs.isProfileDirty() || prefs.isSettingsDirty() || prefs.isUsernameClaimPending()) {
            return "Offline  •  Pending profile/settings sync";
        }
        return "Offline  •  " + handle;
    }

    private void refreshSyncStateInternal() {
        boolean configured = tryInitFirebase();
        boolean netUp = hasAnyInternetTransport();
        boolean busy;
        synchronized (authLock) {
            busy = authInFlight || deltaTxInFlight.get() || initialPullInFlight.get();
        }

        if (!configured) {
            currentSyncState = SyncState.UNCONFIGURED;
        } else if (!lastSyncError.isEmpty() && netUp) {
            currentSyncState = SyncState.ERROR;
        } else if (!netUp && !firebaseSocketConnected) {
            currentSyncState = SyncState.OFFLINE;
        } else if (busy) {
            currentSyncState = SyncState.SYNCING;
        } else if (firebaseSocketConnected && prefs.hasCompletedInitialCloudPull()
                && !prefs.isUsernameClaimPending()
                && prefs.getUnsyncedDeltaSeconds() == 0L
                && !prefs.isProfileDirty() && !prefs.isSettingsDirty()) {
            currentSyncState = SyncState.SYNCED;
        } else if (netUp) {
            currentSyncState = SyncState.SYNCING;
        } else {
            currentSyncState = SyncState.OFFLINE;
        }
        notifyObservers();
    }

    private void notifyObservers() {
        final List<ChallengerEntry> snapshot = new ArrayList<>(latestRealUsers);
        final SyncState st = currentSyncState;
        final String text = getFormattedSyncStatus();
        mainHandler.post(() -> {
            for (SyncObserver obs : observers) {
                try {
                    obs.onCloudDataUpdated(snapshot, st, text);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void scheduleRetryBackoff() {
        if (!hasAnyInternetTransport()) return;
        mainHandler.removeCallbacks(retrySyncRunnable);
        long delayMs = consecutiveRetryCount == 0 ? 2500L : (consecutiveRetryCount == 1 ? 6000L : 15000L);
        consecutiveRetryCount = Math.min(consecutiveRetryCount + 1, 5);
        mainHandler.postDelayed(retrySyncRunnable, delayMs);
    }

    // ==================== UNIQUE USERNAME VALIDATION & ATOMIC RESERVATION ====================

    public boolean isUsernameTakenInLocalCache(String rawDisplayName, String myAccountKey) {
        String key = AccountIdentity.normalizeUsernameKey(rawDisplayName);
        if (key.isEmpty()) return false;
        if (BotChallengerEngine.isReservedBotUsername(rawDisplayName)) return true;

        for (ChallengerEntry peer : latestRealUsers) {
            if (peer == null || peer.name == null) continue;
            if (!myAccountKey.isEmpty() && myAccountKey.equals(peer.id)) continue;
            if (key.equals(AccountIdentity.normalizeUsernameKey(peer.name))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Atomically checks and reserves `usernames/{usernameKey}` in Firebase RTDB for `accountKey`.
     * Rejects if reserved by any bot or already owned by a different `accountKey`.
     */
    private void claimUniqueUsernameAtomic(String targetAccountKey,
                                           String rawDisplayName,
                                           OnClaimResult callback) {
        final String cleanDisplay = AccountIdentity.cleanDisplayUsername(rawDisplayName);
        final String localErr = AccountIdentity.validateUsernameLocally(cleanDisplay);
        if (localErr != null) {
            boolean isBotHit = BotChallengerEngine.isReservedBotUsername(cleanDisplay);
            mainHandler.post(() -> callback.onDone(false, isBotHit, localErr));
            return;
        }

        final String usernameKey = AccountIdentity.normalizeUsernameKey(cleanDisplay);
        final String authUid = getCurrentAuthUid();
        if (firebaseDb == null || authUid.isEmpty()) {
            mainHandler.post(() -> callback.onDone(false, false, "Cloud connection not ready"));
            return;
        }

        DatabaseReference nameRef = firebaseDb.getReference("usernames").child(usernameKey);

        // Step 1: Server-first check so existing owners are caught immediately with a friendly error
        nameRef.get()
                .addOnSuccessListener(snapshot -> {
                    if (snapshot.exists()) {
                        String existingOwner = snapshot.child("accountKey").getValue(String.class);
                        if (existingOwner != null && !existingOwner.isEmpty() && !existingOwner.equals(targetAccountKey)) {
                            mainHandler.post(() -> callback.onDone(
                                    false,
                                    true,
                                    "Username \"" + cleanDisplay + "\" is already taken. Please choose another."
                            ));
                            return;
                        }
                    }

                    // Step 2: Atomic transaction to prevent simultaneous race conditions
                    nameRef.runTransaction(new Transaction.Handler() {
                        @NonNull
                        @Override
                        public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                            Object existingVal = currentData.getValue();
                            if (existingVal instanceof Map) {
                                Object existingKeyObj = ((Map<?, ?>) existingVal).get("accountKey");
                                if (existingKeyObj instanceof String) {
                                    String existingKey = (String) existingKeyObj;
                                    if (!existingKey.isEmpty() && !existingKey.equals(targetAccountKey)) {
                                        return Transaction.abort();
                                    }
                                }
                            }
                            Map<String, Object> claim = new HashMap<>();
                            claim.put("accountKey", targetAccountKey);
                            claim.put("displayName", cleanDisplay);
                            claim.put("ownerUid", authUid);
                            claim.put("claimedAtEpoch", System.currentTimeMillis() / 1000L);
                            currentData.setValue(claim);
                            return Transaction.success(currentData);
                        }

                        @Override
                        public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot currentData) {
                            if (error == null && committed) {
                                firebaseSocketConnected = true;
                                mainHandler.post(() -> callback.onDone(true, false, ""));
                                return;
                            }
                            if (error == null) {
                                // Transaction aborted because another accountKey already owns this username
                                mainHandler.post(() -> callback.onDone(
                                        false,
                                        true,
                                        "Username \"" + cleanDisplay + "\" is already taken. Please choose another."
                                ));
                                return;
                            }
                            if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                                // Distinguish between race-condition ownership collision vs unpublished rules
                                nameRef.get().addOnSuccessListener(checkSnap -> {
                                    String owner = checkSnap.child("accountKey").getValue(String.class);
                                    if (owner != null && !owner.isEmpty() && !owner.equals(targetAccountKey)) {
                                        mainHandler.post(() -> callback.onDone(
                                                false,
                                                true,
                                                "Username \"" + cleanDisplay + "\" is already taken. Please choose another."
                                        ));
                                    } else {
                                        lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                                        refreshSyncStateInternal();
                                        mainHandler.post(() -> callback.onDone(false, false, lastSyncError));
                                    }
                                }).addOnFailureListener(e2 -> {
                                    lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                                    refreshSyncStateInternal();
                                    mainHandler.post(() -> callback.onDone(false, false, lastSyncError));
                                });
                            } else {
                                mainHandler.post(() -> callback.onDone(false, false, "Network error: " + error.getMessage()));
                            }
                        }
                    });
                })
                .addOnFailureListener(e -> {
                    String raw = safeMsg(e).toLowerCase(Locale.US);
                    if (raw.contains("permission")) {
                        lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                        refreshSyncStateInternal();
                        mainHandler.post(() -> callback.onDone(false, false, lastSyncError));
                    } else {
                        mainHandler.post(() -> callback.onDone(false, false, "Network error: " + safeMsg(e)));
                    }
                });
    }

    /**
     * Releases an old username reservation belonging to `accountKey` after a rename.
     * Uses a 2-step ownership refresh + delete so renames work even across reinstalled devices.
     */
    private void releaseOldUsernameIfOwned(String accountKey, String oldUsernameKey, String newUsernameKey) {
        if (firebaseDb == null || oldUsernameKey == null || oldUsernameKey.isEmpty()) return;
        if (oldUsernameKey.equals(newUsernameKey)) return;
        final String authUid = getCurrentAuthUid();
        if (authUid.isEmpty()) return;

        DatabaseReference oldRef = firebaseDb.getReference("usernames").child(oldUsernameKey);
        oldRef.get().addOnSuccessListener(snap -> {
            if (!snap.exists()) return;
            String ownerAcct = snap.child("accountKey").getValue(String.class);
            if (!accountKey.equals(ownerAcct)) return;

            String ownerUid = snap.child("ownerUid").getValue(String.class);
            if (authUid.equals(ownerUid)) {
                oldRef.removeValue();
            } else {
                String disp = snap.child("displayName").getValue(String.class);
                Map<String, Object> refresh = new HashMap<>();
                refresh.put("accountKey", accountKey);
                refresh.put("displayName", disp != null && disp.length() >= 3 ? disp : "OldName");
                refresh.put("ownerUid", authUid);
                refresh.put("claimedAtEpoch", System.currentTimeMillis() / 1000L);
                oldRef.setValue(refresh).addOnSuccessListener(unused -> oldRef.removeValue());
            }
        });
    }

    // ==================== FIRST-LAUNCH ONBOARDING & ACCOUNT SWITCH ====================

    /**
     * First-launch onboarding & account-switch entry point requiring Email + Unique Username.
     * - Checks bot list + cached peers + Firebase `usernames/{usernameKey}` BEFORE letting user proceed.
     * - Restores existing cloud progress (focus time, Profile ID, exam, settings) if email already exists.
     */
    public void onboardWithEmailAndUsername(String rawEmail,
                                            String rawUsername,
                                            boolean isAccountSwitch,
                                            @Nullable OnAccountActionResult callback) {
        final String normEmail = AccountIdentity.normalizeEmail(rawEmail);
        if (!AccountIdentity.isValidEmail(normEmail)) {
            if (callback != null) mainHandler.post(() -> callback.onResult(false, false, "Please enter a valid email address."));
            return;
        }

        final String cleanName = AccountIdentity.cleanDisplayUsername(rawUsername);
        final String targetAccountKey = AccountIdentity.deriveAccountKey(normEmail);

        // If switching accounts and username was left empty, allow restoring existing cloud username
        final boolean allowRestoreExistingName = isAccountSwitch && cleanName.isEmpty();

        if (!allowRestoreExistingName) {
            String localErr = AccountIdentity.validateUsernameLocally(cleanName);
            if (localErr != null) {
                boolean botHit = BotChallengerEngine.isReservedBotUsername(cleanName);
                if (callback != null) mainHandler.post(() -> callback.onResult(false, botHit, localErr));
                return;
            }
            if (isUsernameTakenInLocalCache(cleanName, targetAccountKey)) {
                if (callback != null) {
                    mainHandler.post(() -> callback.onResult(
                            false,
                            true,
                            "Username \"" + cleanName + "\" is already taken. Please choose another."
                    ));
                }
                return;
            }
        }

        if (!tryInitFirebase()) {
            if (allowRestoreExistingName) {
                if (callback != null) mainHandler.post(() -> callback.onResult(false, false, "Please enter a unique username."));
                return;
            }
            detachAllListeners();
            prefs.setLinkedAccount(normEmail, cleanName, isAccountSwitch, false);
            currentSyncState = SyncState.UNCONFIGURED;
            notifyObservers();
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(true, false, "Saved locally (configure Firebase for cloud sync)"));
            }
            return;
        }

        try {
            firebaseDb.goOnline();
        } catch (Exception ignored) {
        }

        if (!hasAnyInternetTransport()) {
            if (allowRestoreExistingName) {
                if (callback != null) mainHandler.post(() -> callback.onResult(false, false, "Offline — enter a username to continue offline."));
                return;
            }
            detachAllListeners();
            prefs.setLinkedAccount(normEmail, cleanName, isAccountSwitch, false);
            currentSyncState = SyncState.OFFLINE;
            notifyObservers();
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(true, false, "Offline — will verify username & sync once online"));
            }
            return;
        }

        lastSyncError = "";
        consecutiveRetryCount = 0;
        currentSyncState = SyncState.SYNCING;
        notifyObservers();

        ensureSignedIn(() -> {
            if (allowRestoreExistingName) {
                // Switch account by email: pull cloud profile first to check if it already has a valid username
                DatabaseReference userRoot = firebaseDb.getReference("users").child(targetAccountKey);
                userRoot.get().addOnSuccessListener(snap -> {
                    String existingCloudName = snap.child("profile").child("name").getValue(String.class);
                    if (existingCloudName != null && AccountIdentity.validateUsernameLocally(existingCloudName) == null) {
                        finalizeEmailRestore(normEmail, existingCloudName, isAccountSwitch, true, false, callback);
                    } else {
                        if (callback != null) {
                            mainHandler.post(() -> callback.onResult(
                                    false,
                                    false,
                                    "New email account — please also enter a unique username."
                            ));
                        }
                    }
                }).addOnFailureListener(e -> {
                    String raw = safeMsg(e).toLowerCase(Locale.US);
                    String msg = raw.contains("permission")
                            ? "Permission Denied: Publish v5.1 database.rules.json"
                            : "Could not check account: " + safeMsg(e);
                    if (callback != null) mainHandler.post(() -> callback.onResult(false, false, msg));
                });
                return;
            }

            // Atomically verify & claim the requested unique username BEFORE committing onboarding
            claimUniqueUsernameAtomic(targetAccountKey, cleanName, (claimed, takenByOther, errMsg) -> {
                if (!claimed) {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onResult(false, takenByOther, errMsg));
                    }
                    return;
                }
                finalizeEmailRestore(normEmail, cleanName, isAccountSwitch, true, true, callback);
            });
        }, () -> {
            refreshSyncStateInternal();
            String msg = lastSyncError.isEmpty() ? "Could not reach Firebase right now. Check connection and try again." : lastSyncError;
            if (callback != null) mainHandler.post(() -> callback.onResult(false, false, msg));
        });
    }

    private void finalizeEmailRestore(String normEmail,
                                      String verifiedDisplayName,
                                      boolean isAccountSwitch,
                                      boolean claimConfirmed,
                                      boolean preferChosenUsername,
                                      @Nullable OnAccountActionResult callback) {
        detachAllListeners();
        deltaTxInFlight.set(false);
        initialPullInFlight.set(false);

        prefs.setLinkedAccount(normEmail, verifiedDisplayName, isAccountSwitch, claimConfirmed);
        loadCachedRealUsers();

        performInitialPullThenSync(prefs.isSessionRunning(), preferChosenUsername, (restored, msg) -> {
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(true, false, msg));
            }
        });
    }

    /**
     * Profile Dialog (`MY ID`) save handler: validates and atomically claims any new username
     * BEFORE allowing the rename so no user can switch to a bot name or another user's username.
     */
    public void updateProfileWithUniqueUsername(String newProfileId,
                                                String rawNewUsername,
                                                String newExam,
                                                boolean newGhostMode,
                                                @Nullable OnAccountActionResult callback) {
        final String cleanName = AccountIdentity.cleanDisplayUsername(rawNewUsername);
        final String localErr = AccountIdentity.validateUsernameLocally(cleanName);
        if (localErr != null) {
            boolean botHit = BotChallengerEngine.isReservedBotUsername(cleanName);
            if (callback != null) mainHandler.post(() -> callback.onResult(false, botHit, localErr));
            return;
        }

        final String accountKey = prefs.getAccountKey();
        final String newKey = AccountIdentity.normalizeUsernameKey(cleanName);
        final String oldKey = prefs.getClaimedUsernameKey().isEmpty()
                ? AccountIdentity.normalizeUsernameKey(prefs.getUserNickname())
                : prefs.getClaimedUsernameKey();

        final boolean usernameChanged = !newKey.equals(oldKey) || prefs.isUsernameClaimPending();

        if (!usernameChanged) {
            prefs.setLocalProfileId(newProfileId);
            prefs.setUserNickname(cleanName);
            prefs.setUserExam(newExam);
            prefs.setGhostMode(newGhostMode);
            syncNow(prefs.isSessionRunning(), false);
            if (callback != null) mainHandler.post(() -> callback.onResult(true, false, "Profile updated!"));
            return;
        }

        if (isUsernameTakenInLocalCache(cleanName, accountKey)) {
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(
                        false,
                        true,
                        "Username \"" + cleanName + "\" is already taken. Please choose another."
                ));
            }
            return;
        }

        if (!tryInitFirebase() || !hasAnyInternetTransport()) {
            prefs.setLocalProfileId(newProfileId);
            prefs.setUserNickname(cleanName);
            prefs.setUsernameClaimPending(true);
            prefs.setUserExam(newExam);
            prefs.setGhostMode(newGhostMode);
            refreshSyncStateInternal();
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(true, false, "Saved locally — username will verify when back online"));
            }
            return;
        }

        ensureSignedIn(() -> claimUniqueUsernameAtomic(accountKey, cleanName, (claimed, takenByOther, errMsg) -> {
            if (!claimed) {
                if (callback != null) mainHandler.post(() -> callback.onResult(false, takenByOther, errMsg));
                return;
            }
            releaseOldUsernameIfOwned(accountKey, oldKey, newKey);
            prefs.setLocalProfileId(newProfileId);
            prefs.setUserNickname(cleanName);
            prefs.setClaimedUsernameKey(newKey);
            prefs.setUsernameClaimPending(false);
            prefs.setUserExam(newExam);
            prefs.setGhostMode(newGhostMode);
            if (lastSyncError.contains("Username")) {
                lastSyncError = "";
            }
            syncNow(prefs.isSessionRunning(), false);
            if (callback != null) mainHandler.post(() -> callback.onResult(true, false, "Profile & unique username saved!"));
        }), () -> {
            if (callback != null) mainHandler.post(() -> callback.onResult(false, false, "Could not connect to verify username."));
        });
    }

    // ==================== AUTH QUEUE & SERVER-FIRST INITIAL PULL ====================

    private void ensureSignedIn(Runnable onReady, @Nullable Runnable onFailed) {
        if (!tryInitFirebase()) {
            if (onFailed != null) onFailed.run();
            return;
        }
        if (firebaseAuth.getCurrentUser() != null) {
            if (onReady != null) onReady.run();
            return;
        }

        boolean shouldStartSignIn;
        synchronized (authLock) {
            if (onReady != null) pendingAuthSuccess.add(onReady);
            if (onFailed != null) pendingAuthFailure.add(onFailed);
            if (!authInFlight) {
                authInFlight = true;
                shouldStartSignIn = true;
            } else {
                shouldStartSignIn = false;
            }
        }

        if (!shouldStartSignIn) return;

        refreshSyncStateInternal();
        firebaseAuth.signInAnonymously()
                .addOnSuccessListener(result -> {
                    List<Runnable> callbacks;
                    synchronized (authLock) {
                        authInFlight = false;
                        callbacks = new ArrayList<>(pendingAuthSuccess);
                        pendingAuthSuccess.clear();
                        pendingAuthFailure.clear();
                    }
                    if (lastSyncError.startsWith("Auth")) {
                        lastSyncError = "";
                    }
                    refreshSyncStateInternal();
                    for (Runnable r : callbacks) {
                        try {
                            r.run();
                        } catch (Exception ignored) {
                        }
                    }
                })
                .addOnFailureListener(e -> {
                    List<Runnable> failCallbacks;
                    synchronized (authLock) {
                        authInFlight = false;
                        failCallbacks = new ArrayList<>(pendingAuthFailure);
                        pendingAuthSuccess.clear();
                        pendingAuthFailure.clear();
                    }
                    String raw = safeMsg(e).toLowerCase(Locale.US);
                    if (raw.contains("operation_not_allowed") || raw.contains("admin") || raw.contains("restricted")) {
                        lastSyncError = "Auth Error: Enable Anonymous Auth in Firebase";
                    } else if (raw.contains("network") || raw.contains("timeout") || raw.contains("unable to resolve")) {
                        lastSyncError = "";
                        scheduleRetryBackoff();
                    } else {
                        lastSyncError = "Auth Error: " + safeMsg(e);
                        scheduleRetryBackoff();
                    }
                    refreshSyncStateInternal();
                    for (Runnable r : failCallbacks) {
                        try {
                            r.run();
                        } catch (Exception ignored) {
                        }
                    }
                });
    }

    private interface OnPullDone {
        void onPullDone(boolean restored, String message);
    }

    private void performInitialPullThenSync(boolean isLiveNow,
                                            boolean keepLocalChosenUsername,
                                            @Nullable OnPullDone callback) {
        final String accountKey = prefs.getAccountKey();
        final String todayKey = PrefsManager.getTodayIstKey();
        if (accountKey.isEmpty() || firebaseDb == null) {
            if (callback != null) mainHandler.post(() -> callback.onPullDone(false, "No email linked"));
            return;
        }
        if (!initialPullInFlight.compareAndSet(false, true)) {
            return;
        }

        currentSyncState = SyncState.SYNCING;
        notifyObservers();

        DatabaseReference userRoot = firebaseDb.getReference("users").child(accountKey);
        try {
            userRoot.keepSynced(true);
        } catch (Exception ignored) {
        }

        userRoot.get()
                .addOnSuccessListener(snapshot -> {
                    initialPullInFlight.set(false);
                    firebaseSocketConnected = true;
                    lastSyncError = "";
                    consecutiveRetryCount = 0;

                    if (!accountKey.equals(prefs.getAccountKey())) {
                        if (callback != null) mainHandler.post(() -> callback.onPullDone(false, "Account changed"));
                        return;
                    }

                    boolean restoredSomething = false;

                    // 1. Restore Profile (and release previous username if returning user chose a new unique one)
                    DataSnapshot profileSnap = snapshot.child("profile");
                    if (profileSnap.exists()) {
                        String oldCloudName = profileSnap.child("name").getValue(String.class);
                        String oldCloudKey = AccountIdentity.normalizeUsernameKey(oldCloudName);
                        String newLocalKey = AccountIdentity.normalizeUsernameKey(prefs.getUserNickname());
                        applyProfileSnapshot(profileSnap, true, keepLocalChosenUsername);
                        if (keepLocalChosenUsername && !oldCloudKey.isEmpty() && !oldCloudKey.equals(newLocalKey)) {
                            releaseOldUsernameIfOwned(accountKey, oldCloudKey, newLocalKey);
                        }
                        restoredSomething = true;
                    } else {
                        prefs.setProfileDirty(true);
                        prefs.setProfileUpdatedAtEpoch(System.currentTimeMillis() / 1000L);
                    }

                    // 2. Restore Settings
                    DataSnapshot settingsSnap = snapshot.child("settings");
                    if (settingsSnap.exists()) {
                        applySettingsSnapshot(settingsSnap, true);
                        restoredSomething = true;
                    } else {
                        prefs.setSettingsDirty(true);
                        prefs.setSettingsUpdatedAtEpoch(System.currentTimeMillis() / 1000L);
                    }

                    // 3. Restore Today's Focus Seconds (NEVER overwrite higher server value with 0!)
                    DataSnapshot dailySnap = snapshot.child("daily").child(todayKey);
                    if (dailySnap.exists()) {
                        long serverSec = readLongSafe(dailySnap.child("todaySeconds").getValue(), 0L);
                        if (serverSec > 0L) {
                            prefs.applyCloudDailyTotal(todayKey, serverSec);
                            restoredSomething = true;
                        }
                    }

                    prefs.markInitialCloudPullComplete(accountKey);
                    attachLiveListenersIfNeeded();
                    flushAllPendingToCloud(isLiveNow);

                    if (callback != null) {
                        final boolean restored = restoredSomething;
                        final long restoredSec = prefs.getTodayStudySeconds();
                        String doneMsg = restored
                                ? ("Cloud restored! (" + UsageStatsHelper.formatSecondsCompact(restoredSec) + " today)")
                                : "Profile & Cloud Save ready!";
                        mainHandler.post(() -> callback.onPullDone(restored, doneMsg));
                    }
                })
                .addOnFailureListener(e -> {
                    initialPullInFlight.set(false);
                    String raw = safeMsg(e).toLowerCase(Locale.US);
                    if (raw.contains("permission")) {
                        lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                    } else if (raw.contains("offline") || raw.contains("network") || raw.contains("disconnected")) {
                        lastSyncError = "";
                        firebaseSocketConnected = false;
                        scheduleRetryBackoff();
                    } else {
                        lastSyncError = "Cloud Pull Error: " + safeMsg(e);
                        scheduleRetryBackoff();
                    }
                    refreshSyncStateInternal();
                    if (callback != null) {
                        String msg = lastSyncError.isEmpty()
                                ? "Queued — will auto-restore when connected"
                                : lastSyncError;
                        mainHandler.post(() -> callback.onPullDone(false, msg));
                    }
                });
    }

    // ==================== MAIN AUTOMATIC SYNC ENTRY POINTS ====================

    public void forceRetrySync(boolean isLiveNow) {
        lastSyncError = "";
        consecutiveRetryCount = 0;
        if (firebaseDb != null) {
            try {
                firebaseDb.goOnline();
            } catch (Exception ignored) {
            }
        }
        syncNow(isLiveNow, true);
    }

    public void syncNow(boolean isLiveNow, boolean forceReattachListeners) {
        if (!prefs.hasUserEmail()) return;

        if (!tryInitFirebase()) {
            currentSyncState = SyncState.UNCONFIGURED;
            notifyObservers();
            return;
        }

        if (firebaseDb != null) {
            try {
                firebaseDb.goOnline();
            } catch (Exception ignored) {
            }
        }

        if (!hasAnyInternetTransport()) {
            firebaseSocketConnected = false;
            refreshSyncStateInternal();
            return;
        }

        if (forceReattachListeners) {
            detachAllListeners();
        }

        ensureSignedIn(() -> {
            // If user onboarded/renamed while offline, atomically claim their username first
            if (prefs.isUsernameClaimPending()) {
                final String accountKey = prefs.getAccountKey();
                final String pendingName = prefs.getUserNickname();
                claimUniqueUsernameAtomic(accountKey, pendingName, (claimed, takenByOther, errMsg) -> {
                    if (claimed) {
                        prefs.setClaimedUsernameKey(AccountIdentity.normalizeUsernameKey(pendingName));
                        prefs.setUsernameClaimPending(false);
                        if (lastSyncError.contains("Username")) lastSyncError = "";
                        continueSyncAfterUsernameVerified(isLiveNow);
                    } else if (takenByOther) {
                        lastSyncError = "Username taken — tap MY ID to pick a unique name";
                        refreshSyncStateInternal();
                    } else {
                        refreshSyncStateInternal();
                    }
                });
                return;
            }
            continueSyncAfterUsernameVerified(isLiveNow);
        }, this::refreshSyncStateInternal);
    }

    private void continueSyncAfterUsernameVerified(boolean isLiveNow) {
        if (!prefs.hasCompletedInitialCloudPull()) {
            performInitialPullThenSync(isLiveNow, !prefs.isUsernameClaimPending() && prefs.isProfileDirty(), null);
            return;
        }
        attachLiveListenersIfNeeded();
        flushAllPendingToCloud(isLiveNow);
    }

    /**
     * Provides the initialized, authenticated FirebaseDatabase instance on demand (used strictly
     * for one-time payment receipt verification right after a user initiates payment).
     */
    public void withAuthenticatedDatabase(@NonNull OnDatabaseReadyCallback callback) {
        if (!tryInitFirebase() || firebaseDb == null) {
            mainHandler.post(() -> callback.onUnavailable("Cloud verification is not configured."));
            return;
        }
        try {
            firebaseDb.goOnline();
        } catch (Exception ignored) {
        }
        if (!hasAnyInternetTransport()) {
            mainHandler.post(() -> callback.onUnavailable("Connect to the internet to verify payment."));
            return;
        }
        ensureSignedIn(
                () -> mainHandler.post(() -> callback.onReady(firebaseDb, prefs.getAccountKey())),
                () -> mainHandler.post(() -> callback.onUnavailable("Could not connect to verification server."))
        );
    }

    public void syncProfileAndSettingsNow() {
        syncNow(prefs.isSessionRunning(), false);
    }

    private void flushAllPendingToCloud(boolean isLiveNow) {
        String accountKey = prefs.getAccountKey();
        if (accountKey.isEmpty() || firebaseDb == null || !prefs.hasCompletedInitialCloudPull()) {
            return;
        }

        if (prefs.isProfileDirty() && !prefs.isUsernameClaimPending()) {
            pushProfileToCloud(accountKey);
        }
        if (prefs.isSettingsDirty()) {
            pushSettingsToCloud(accountKey);
        }
        flushUnsyncedDeltaAndMirror(accountKey, isLiveNow);
    }

    private void pushProfileToCloud(String accountKey) {
        final long nowEpoch = Math.max(prefs.getProfileUpdatedAtEpoch(), System.currentTimeMillis() / 1000L);
        String cleanName = AccountIdentity.cleanDisplayUsername(prefs.getUserNickname());
        if (AccountIdentity.validateUsernameLocally(cleanName) != null) {
            return;
        }

        // ZERO EMAIL FIELD IN CLOUD PROFILE — keeps email strictly private on the user's device!
        Map<String, Object> profile = new HashMap<>();
        profile.put("profileId", prefs.getOrCreateLocalProfileId());
        profile.put("name", cleanName);
        profile.put("exam", prefs.getUserExam());
        profile.put("ghostMode", prefs.isGhostMode());
        profile.put("updatedAtEpoch", nowEpoch);

        firebaseDb.getReference("users")
                .child(accountKey)
                .child("profile")
                .setValue(profile)
                .addOnSuccessListener(unused -> {
                    firebaseSocketConnected = true;
                    if (lastSyncError.contains("Permission") || lastSyncError.contains("Profile")) {
                        lastSyncError = "";
                    }
                    if (prefs.getProfileUpdatedAtEpoch() <= nowEpoch) {
                        prefs.setProfileDirty(false);
                        prefs.setProfileUpdatedAtEpoch(nowEpoch);
                    }
                    refreshSyncStateInternal();
                })
                .addOnFailureListener(e -> {
                    handleWriteError("Profile", e);
                    refreshSyncStateInternal();
                });
    }

    private void pushSettingsToCloud(String accountKey) {
        final long nowEpoch = Math.max(prefs.getSettingsUpdatedAtEpoch(), System.currentTimeMillis() / 1000L);
        Map<String, Object> settings = new HashMap<>();
        settings.put("timerPresetSeconds", prefs.getTimerPresetSeconds());
        settings.put("isTimerMode", prefs.isTimerMode());
        settings.put("alwaysActive", prefs.isAlwaysActive());
        settings.put("blockShorts", prefs.isBlockShorts());
        settings.put("blockReels", prefs.isBlockReels());
        settings.put("ytStudyMode", prefs.isYtStudyModeCombined());
        settings.put("autoFocusOnEduYt", prefs.isAutoFocusOnEduYt());
        settings.put("blockNonEduYt", prefs.isBlockNonEduYt());
        settings.put("studyChannels", prefs.getStudyChannels());
        settings.put("updatedAtEpoch", nowEpoch);

        firebaseDb.getReference("users")
                .child(accountKey)
                .child("settings")
                .setValue(settings)
                .addOnSuccessListener(unused -> {
                    firebaseSocketConnected = true;
                    if (prefs.getSettingsUpdatedAtEpoch() <= nowEpoch) {
                        prefs.setSettingsDirty(false);
                        prefs.setSettingsUpdatedAtEpoch(nowEpoch);
                    }
                    refreshSyncStateInternal();
                })
                .addOnFailureListener(e -> {
                    handleWriteError("Settings", e);
                    refreshSyncStateInternal();
                });
    }

    private void flushUnsyncedDeltaAndMirror(String accountKey, boolean isLiveNow) {
        final String todayKey = PrefsManager.getTodayIstKey();
        final long deltaToCommit = prefs.getUnsyncedDeltaSeconds();

        if (deltaToCommit <= 0L) {
            mirrorChallengerEntry(accountKey, todayKey, prefs.getTodayStudySeconds(), isLiveNow);
            return;
        }

        if (!deltaTxInFlight.compareAndSet(false, true)) {
            return;
        }

        currentSyncState = SyncState.SYNCING;
        notifyObservers();

        DatabaseReference dailyNode = firebaseDb.getReference("users")
                .child(accountKey)
                .child("daily")
                .child(todayKey);

        dailyNode.child("todaySeconds").runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                long base = readLongSafe(currentData.getValue(), 0L);
                long updated = Math.min(86400L, base + deltaToCommit);
                currentData.setValue(updated);
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot currentData) {
                deltaTxInFlight.set(false);
                if (error == null && committed && currentData != null) {
                    firebaseSocketConnected = true;
                    lastSyncError = "";
                    consecutiveRetryCount = 0;

                    long serverTotal = readLongSafe(currentData.getValue(), prefs.getTodayStudySeconds());

                    if (accountKey.equals(prefs.getAccountKey())) {
                        prefs.onCloudDeltaCommitted(todayKey, deltaToCommit, serverTotal);
                        dailyNode.child("lastUpdatedEpoch").setValue(System.currentTimeMillis() / 1000L);
                        mirrorChallengerEntry(accountKey, todayKey, serverTotal, isLiveNow);

                        if (prefs.getUnsyncedDeltaSeconds() > 0L && hasAnyInternetTransport()) {
                            flushUnsyncedDeltaAndMirror(accountKey, prefs.isSessionRunning());
                            return;
                        }
                    }
                    refreshSyncStateInternal();
                } else {
                    if (error != null) {
                        if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                            lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                        } else if (error.getCode() == DatabaseError.DISCONNECTED
                                || error.getCode() == DatabaseError.NETWORK_ERROR) {
                            firebaseSocketConnected = false;
                            scheduleRetryBackoff();
                        } else {
                            lastSyncError = "Sync Retry: " + error.getMessage();
                            scheduleRetryBackoff();
                        }
                    } else {
                        scheduleRetryBackoff();
                    }
                    refreshSyncStateInternal();
                }
            }
        });
    }

    private void mirrorChallengerEntry(String accountKey, String todayKey, long serverTotalSeconds, boolean isLiveNow) {
        if (firebaseDb == null || accountKey.isEmpty() || prefs.isUsernameClaimPending()) return;

        String cleanName = AccountIdentity.cleanDisplayUsername(prefs.getUserNickname());
        if (AccountIdentity.validateUsernameLocally(cleanName) != null) return;

        DatabaseReference challengerRef = firebaseDb.getReference("app_challengers")
                .child(todayKey)
                .child(accountKey);

        if (prefs.isGhostMode()) {
            challengerRef.removeValue()
                    .addOnSuccessListener(unused -> {
                        firebaseSocketConnected = true;
                        refreshSyncStateInternal();
                    });
            return;
        }

        long safeSeconds = Math.max(0L, Math.min(86400L, Math.max(serverTotalSeconds, prefs.getSyncedCloudSeconds())));
        Map<String, Object> payload = new HashMap<>();
        payload.put("accountKey", accountKey);
        payload.put("profileId", prefs.getOrCreateLocalProfileId());
        payload.put("name", cleanName);
        payload.put("exam", prefs.getUserExam());
        payload.put("source", "app");
        payload.put("todaySeconds", safeSeconds);
        payload.put("isLive", isLiveNow);
        payload.put("lastUpdatedEpoch", System.currentTimeMillis() / 1000L);

        challengerRef.setValue(payload)
                .addOnSuccessListener(unused -> {
                    firebaseSocketConnected = true;
                    if (lastSyncError.contains("Rank")) {
                        lastSyncError = "";
                    }
                    refreshSyncStateInternal();
                })
                .addOnFailureListener(e -> {
                    handleWriteError("Rank", e);
                    refreshSyncStateInternal();
                });
    }

    private void handleWriteError(String section, Exception e) {
        String raw = safeMsg(e).toLowerCase(Locale.US);
        if (raw.contains("permission")) {
            lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
        } else if (raw.contains("network") || raw.contains("offline")) {
            firebaseSocketConnected = false;
            scheduleRetryBackoff();
        } else {
            lastSyncError = section + " Sync Error: " + safeMsg(e);
            scheduleRetryBackoff();
        }
    }

    // ==================== REAL-TIME LISTENERS ====================

    private synchronized void attachLiveListenersIfNeeded() {
        String accountKey = prefs.getAccountKey();
        String todayKey = PrefsManager.getTodayIstKey();
        if (firebaseDb == null || accountKey.isEmpty()) return;

        if (accountKey.equals(attachedAccountKey)
                && todayKey.equals(attachedDateKey)
                && challengersListener != null
                && userDailyListener != null) {
            return;
        }

        detachAllListeners();
        attachedAccountKey = accountKey;
        attachedDateKey = todayKey;

        userDailyRef = firebaseDb.getReference("users").child(accountKey).child("daily").child(todayKey);
        try {
            userDailyRef.keepSynced(true);
        } catch (Exception ignored) {
        }
        userDailyListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                firebaseSocketConnected = true;
                if (!accountKey.equals(prefs.getAccountKey())) return;
                long serverSec = readLongSafe(snapshot.child("todaySeconds").getValue(), -1L);
                if (serverSec >= 0L) {
                    prefs.applyCloudDailyTotal(todayKey, serverSec);
                }
                refreshSyncStateInternal();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                    lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                }
                refreshSyncStateInternal();
            }
        };
        userDailyRef.addValueEventListener(userDailyListener);

        userProfileRef = firebaseDb.getReference("users").child(accountKey).child("profile");
        userProfileListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!accountKey.equals(prefs.getAccountKey()) || !snapshot.exists()) return;
                applyProfileSnapshot(snapshot, false, false);
                refreshSyncStateInternal();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
            }
        };
        userProfileRef.addValueEventListener(userProfileListener);

        userSettingsRef = firebaseDb.getReference("users").child(accountKey).child("settings");
        userSettingsListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!accountKey.equals(prefs.getAccountKey()) || !snapshot.exists()) return;
                applySettingsSnapshot(snapshot, false);
                refreshSyncStateInternal();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
            }
        };
        userSettingsRef.addValueEventListener(userSettingsListener);

        challengersRef = firebaseDb.getReference("app_challengers").child(todayKey);
        try {
            challengersRef.keepSynced(true);
        } catch (Exception ignored) {
        }
        challengersListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                firebaseSocketConnected = true;
                String myAccountKey = prefs.getAccountKey();
                String myProfileId = prefs.getOrCreateLocalProfileId();

                List<ChallengerEntry> fresh = new ArrayList<>();
                for (DataSnapshot child : snapshot.getChildren()) {
                    ChallengerEntry e = parseChallengerSnapshot(child, myAccountKey, myProfileId);
                    if (e != null) fresh.add(e);
                }

                latestRealUsers.clear();
                latestRealUsers.addAll(fresh);
                persistRealUsersCache(todayKey, fresh);
                refreshSyncStateInternal();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                    lastSyncError = "Permission Denied: Publish v5.1 database.rules.json";
                }
                refreshSyncStateInternal();
            }
        };
        challengersRef.addValueEventListener(challengersListener);
    }

    private void applyProfileSnapshot(DataSnapshot snap, boolean forceInitialRestore, boolean keepLocalUsername) {
        long rEpoch = readLongSafe(snap.child("updatedAtEpoch").getValue(), 0L);
        if (!forceInitialRestore && prefs.isProfileDirty() && prefs.getProfileUpdatedAtEpoch() > rEpoch) {
            return;
        }
        String profileId = snap.child("profileId").getValue(String.class);
        String name = snap.child("name").getValue(String.class);
        String exam = snap.child("exam").getValue(String.class);
        Boolean ghost = snap.child("ghostMode").getValue(Boolean.class);
        prefs.applyCloudProfile(profileId, name, exam, ghost != null && ghost, rEpoch, keepLocalUsername);
    }

    private void applySettingsSnapshot(DataSnapshot snap, boolean forceInitialRestore) {
        long rEpoch = readLongSafe(snap.child("updatedAtEpoch").getValue(), 0L);
        if (!forceInitialRestore && prefs.isSettingsDirty() && prefs.getSettingsUpdatedAtEpoch() > rEpoch) {
            return;
        }

        long preset = readLongSafe(snap.child("timerPresetSeconds").getValue(), prefs.getTimerPresetSeconds());
        Boolean isTimer = snap.child("isTimerMode").getValue(Boolean.class);
        Boolean alwaysActive = snap.child("alwaysActive").getValue(Boolean.class);
        Boolean blockShorts = snap.child("blockShorts").getValue(Boolean.class);
        Boolean blockReels = snap.child("blockReels").getValue(Boolean.class);
        Boolean ytStudyMode = snap.child("ytStudyMode").getValue(Boolean.class);
        Boolean autoFocusOpt = snap.child("autoFocusOnEduYt").getValue(Boolean.class);
        Boolean blockNonEduOpt = snap.child("blockNonEduYt").getValue(Boolean.class);

        List<String> channels = null;
        DataSnapshot chSnap = snap.child("studyChannels");
        if (chSnap.exists()) {
            channels = new ArrayList<>();
            for (DataSnapshot item : chSnap.getChildren()) {
                String ch = item.getValue(String.class);
                if (ch != null && !ch.trim().isEmpty()) {
                    channels.add(ch.trim());
                }
            }
        }

        prefs.applyCloudSettings(
                preset,
                isTimer != null ? isTimer : prefs.isTimerMode(),
                alwaysActive != null ? alwaysActive : prefs.isAlwaysActive(),
                blockShorts != null ? blockShorts : prefs.isBlockShorts(),
                blockReels != null ? blockReels : prefs.isBlockReels(),
                ytStudyMode != null ? ytStudyMode : prefs.isYtStudyModeCombined(),
                autoFocusOpt,
                blockNonEduOpt,
                channels,
                rEpoch
        );
    }

    private ChallengerEntry parseChallengerSnapshot(DataSnapshot child, String myAccountKey, String myProfileId) {
        try {
            String rawName = child.child("name").getValue(String.class);
            if (rawName == null || rawName.trim().isEmpty()) return null;
            // Defensive privacy guard: never render an email address if legacy data had one
            String safeName = rawName.contains("@") ? "Scholar" : rawName.trim();

            String accountKey = child.child("accountKey").getValue(String.class);
            if (accountKey == null || accountKey.trim().isEmpty()) {
                accountKey = child.getKey();
            }
            String profileId = child.child("profileId").getValue(String.class);
            String exam = child.child("exam").getValue(String.class);
            long todaySec = readLongSafe(child.child("todaySeconds").getValue(), 0L);
            Boolean live = child.child("isLive").getValue(Boolean.class);
            long updated = readLongSafe(child.child("lastUpdatedEpoch").getValue(), 0L);

            boolean isMe = (!myAccountKey.isEmpty() && myAccountKey.equals(accountKey))
                    || (!myAccountKey.isEmpty() && myAccountKey.equals(child.getKey()))
                    || (profileId != null && !profileId.isEmpty() && profileId.equalsIgnoreCase(myProfileId));

            return new ChallengerEntry(
                    accountKey != null ? accountKey : child.getKey(),
                    profileId != null ? profileId : "",
                    safeName,
                    exam != null ? exam : "General",
                    "app",
                    todaySec,
                    live != null && live,
                    updated,
                    isMe,
                    false
            );
        } catch (Exception e) {
            return null;
        }
    }

    private long readLongSafe(Object raw, long fallback) {
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw instanceof String) {
            try {
                return Long.parseLong(((String) raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private String safeMsg(Exception e) {
        if (e == null || e.getMessage() == null) return "Unknown error";
        String m = e.getMessage().trim();
        return m.length() > 72 ? m.substring(0, 72) + "..." : m;
    }

    private synchronized void detachAllListeners() {
        if (challengersRef != null && challengersListener != null) {
            challengersRef.removeEventListener(challengersListener);
        }
        if (userDailyRef != null && userDailyListener != null) {
            userDailyRef.removeEventListener(userDailyListener);
        }
        if (userProfileRef != null && userProfileListener != null) {
            userProfileRef.removeEventListener(userProfileListener);
        }
        if (userSettingsRef != null && userSettingsListener != null) {
            userSettingsRef.removeEventListener(userSettingsListener);
        }
        challengersListener = null;
        userDailyListener = null;
        userProfileListener = null;
        userSettingsListener = null;
        attachedAccountKey = "";
        attachedDateKey = "";
    }

    // ==================== LOCAL OFFLINE PEERS CACHE ====================

    private void loadCachedRealUsers() {
        String todayKey = PrefsManager.getTodayIstKey();
        String raw = prefs.getCachedRealUsersJsonForDate(todayKey);
        if (raw == null || raw.isEmpty()) return;

        try {
            JSONArray arr = new JSONArray(raw);
            String myAccountKey = prefs.getAccountKey();
            String myProfileId = prefs.getOrCreateLocalProfileId();
            List<ChallengerEntry> restored = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String id = o.optString("id", "u_" + i);
                String pid = o.optString("profileId", "");
                String name = o.optString("name", "Scholar");
                if (name.contains("@")) name = "Scholar";
                boolean isMe = (!myAccountKey.isEmpty() && myAccountKey.equals(id))
                        || (!pid.isEmpty() && pid.equalsIgnoreCase(myProfileId));
                restored.add(new ChallengerEntry(
                        id,
                        pid,
                        name,
                        o.optString("exam", "General"),
                        "app",
                        o.optLong("todaySeconds", 0L),
                        false,
                        o.optLong("lastUpdatedEpoch", 0L),
                        isMe,
                        false
                ));
            }
            latestRealUsers.clear();
            latestRealUsers.addAll(restored);
        } catch (Exception ignored) {
        }
    }

    private void persistRealUsersCache(String todayKey, List<ChallengerEntry> users) {
        try {
            JSONArray arr = new JSONArray();
            for (ChallengerEntry e : users) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("profileId", e.profileId);
                o.put("name", e.name);
                o.put("exam", e.exam);
                o.put("todaySeconds", e.todaySeconds);
                o.put("lastUpdatedEpoch", e.lastUpdatedEpoch);
                arr.put(o);
            }
            prefs.saveCachedRealUsersJson(todayKey, arr.toString());
        } catch (Exception ignored) {
        }
    }
}
