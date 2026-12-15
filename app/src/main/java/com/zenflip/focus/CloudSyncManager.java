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
 * Singleton Offline-First Cloud Sync Engine for ZenFlip v5.2.2:
 * - Strictly binds all user cloud nodes (`users/{auth.uid}`, `app_challengers/{date}/{auth.uid}`,
 *   and `usernames/{usernameKey}.ownerUid`) to Firebase Auth UID (`auth.uid`) so NO other signed-in
 *   user can read, overwrite, or tamper with another user's profile, settings, score, or username.
 * - Zero email or email-hash exposure: neither plaintext email nor any email hash (`accountKey`)
 *   is ever written to Firebase RTDB or published on the leaderboard.
 * - Enforces global case-insensitive username uniqueness across all users & built-in bots via
 *   atomic Firebase RTDB transactions on `usernames/{usernameKey}`.
 * - Uses `NET_CAPABILITY_INTERNET` + `/.info/connected` for reliable LTE & custom ROM connectivity.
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
        void onReady(FirebaseDatabase database, String authUid);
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

    private String attachedUid = "";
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

    public String getCurrentAuthUid() {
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

        String uid = getCurrentAuthUid();
        if (!configured) {
            currentSyncState = SyncState.UNCONFIGURED;
        } else if (!lastSyncError.isEmpty() && netUp) {
            currentSyncState = SyncState.ERROR;
        } else if (!netUp && !firebaseSocketConnected) {
            currentSyncState = SyncState.OFFLINE;
        } else if (busy) {
            currentSyncState = SyncState.SYNCING;
        } else if (firebaseSocketConnected && !uid.isEmpty() && prefs.hasCompletedInitialCloudPull(uid)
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

    // ==================== UNIQUE USERNAME VALIDATION & ATOMIC OWNER-UID RESERVATION ====================

    public boolean isUsernameTakenInLocalCache(String rawDisplayName, String myUid) {
        String key = AccountIdentity.normalizeUsernameKey(rawDisplayName);
        if (key.isEmpty()) return false;
        if (BotChallengerEngine.isReservedBotUsername(rawDisplayName)) return true;

        String myProfileId = prefs.getOrCreateLocalProfileId();
        for (ChallengerEntry peer : latestRealUsers) {
            if (peer == null || peer.name == null) continue;
            if (!myUid.isEmpty() && myUid.equals(peer.id)) continue;
            if (!myProfileId.isEmpty() && myProfileId.equalsIgnoreCase(peer.profileId)) continue;
            if (key.equals(AccountIdentity.normalizeUsernameKey(peer.name))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Atomically checks and reserves `usernames/{usernameKey}` in Firebase RTDB strictly for `auth.uid`.
     * Never writes `accountKey` or `email` into `usernames`.
     */
    private void claimUniqueUsernameAtomic(String rawDisplayName, OnClaimResult callback) {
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

        nameRef.get()
                .addOnSuccessListener(snapshot -> {
                    if (snapshot.exists()) {
                        String existingOwnerUid = snapshot.child("ownerUid").getValue(String.class);
                        if (existingOwnerUid != null && !existingOwnerUid.isEmpty() && !existingOwnerUid.equals(authUid)) {
                            mainHandler.post(() -> callback.onDone(
                                    false,
                                    true,
                                    "Username \"" + cleanDisplay + "\" is already taken. Please choose another."
                            ));
                            return;
                        }
                    }

                    nameRef.runTransaction(new Transaction.Handler() {
                        @NonNull
                        @Override
                        public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                            Object existingVal = currentData.getValue();
                            if (existingVal instanceof Map) {
                                Object existingUidObj = ((Map<?, ?>) existingVal).get("ownerUid");
                                if (existingUidObj instanceof String) {
                                    String existingUid = (String) existingUidObj;
                                    if (!existingUid.isEmpty() && !existingUid.equals(authUid)) {
                                        return Transaction.abort();
                                    }
                                }
                            }
                            Map<String, Object> claim = new HashMap<>();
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
                                mainHandler.post(() -> callback.onDone(
                                        false,
                                        true,
                                        "Username \"" + cleanDisplay + "\" is already taken. Please choose another."
                                ));
                                return;
                            }
                            if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                                nameRef.get().addOnSuccessListener(checkSnap -> {
                                    String owner = checkSnap.child("ownerUid").getValue(String.class);
                                    if (owner != null && !owner.isEmpty() && !owner.equals(authUid)) {
                                        mainHandler.post(() -> callback.onDone(
                                                false,
                                                true,
                                                "Username \"" + cleanDisplay + "\" is already taken. Please choose another."
                                        ));
                                    } else {
                                        lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
                                        refreshSyncStateInternal();
                                        mainHandler.post(() -> callback.onDone(false, false, lastSyncError));
                                    }
                                }).addOnFailureListener(e2 -> {
                                    lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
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
                        lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
                        refreshSyncStateInternal();
                        mainHandler.post(() -> callback.onDone(false, false, lastSyncError));
                    } else {
                        mainHandler.post(() -> callback.onDone(false, false, "Network error: " + safeMsg(e)));
                    }
                });
    }

    /**
     * Releases an old username reservation belonging strictly to `auth.uid` after a rename.
     */
    private void releaseOldUsernameIfOwned(String oldUsernameKey, String newUsernameKey) {
        if (firebaseDb == null || oldUsernameKey == null || oldUsernameKey.isEmpty()) return;
        if (oldUsernameKey.equals(newUsernameKey)) return;
        final String authUid = getCurrentAuthUid();
        if (authUid.isEmpty()) return;

        DatabaseReference oldRef = firebaseDb.getReference("usernames").child(oldUsernameKey);
        oldRef.get().addOnSuccessListener(snap -> {
            if (!snap.exists()) return;
            String ownerUid = snap.child("ownerUid").getValue(String.class);
            if (authUid.equals(ownerUid)) {
                oldRef.removeValue();
            }
        });
    }

    // ==================== FIRST-LAUNCH ONBOARDING & ACCOUNT SWITCH ====================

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
        final boolean allowRestoreExistingName = isAccountSwitch && cleanName.isEmpty();

        if (!allowRestoreExistingName) {
            String localErr = AccountIdentity.validateUsernameLocally(cleanName);
            if (localErr != null) {
                boolean botHit = BotChallengerEngine.isReservedBotUsername(cleanName);
                if (callback != null) mainHandler.post(() -> callback.onResult(false, botHit, localErr));
                return;
            }
            if (isUsernameTakenInLocalCache(cleanName, getCurrentAuthUid())) {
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
            final String uid = getCurrentAuthUid();
            if (uid.isEmpty()) {
                if (callback != null) mainHandler.post(() -> callback.onResult(false, false, "Authentication not ready."));
                return;
            }

            if (allowRestoreExistingName) {
                DatabaseReference userRoot = firebaseDb.getReference("users").child(uid);
                userRoot.get().addOnSuccessListener(snap -> {
                    String existingCloudName = snap.child("profile").child("name").getValue(String.class);
                    if (existingCloudName != null && AccountIdentity.validateUsernameLocally(existingCloudName) == null) {
                        finalizeOnboarding(normEmail, existingCloudName, isAccountSwitch, true, false, callback);
                    } else {
                        if (callback != null) {
                            mainHandler.post(() -> callback.onResult(
                                    false,
                                    false,
                                    "Please enter a unique username to complete setup."
                            ));
                        }
                    }
                }).addOnFailureListener(e -> {
                    String raw = safeMsg(e).toLowerCase(Locale.US);
                    String msg = raw.contains("permission")
                            ? "Permission Denied: Publish v5.2.2 database.rules.json"
                            : "Could not check profile: " + safeMsg(e);
                    if (callback != null) mainHandler.post(() -> callback.onResult(false, false, msg));
                });
                return;
            }

            claimUniqueUsernameAtomic(cleanName, (claimed, takenByOther, errMsg) -> {
                if (!claimed) {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onResult(false, takenByOther, errMsg));
                    }
                    return;
                }
                finalizeOnboarding(normEmail, cleanName, isAccountSwitch, true, true, callback);
            });
        }, () -> {
            refreshSyncStateInternal();
            String msg = lastSyncError.isEmpty() ? "Could not reach Firebase right now. Check connection and try again." : lastSyncError;
            if (callback != null) mainHandler.post(() -> callback.onResult(false, false, msg));
        });
    }

    private void finalizeOnboarding(String normEmail,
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

    public void updateProfileWithUniqueUsername(String newProfileId,
                                                String rawNewUsername,
                                                String newExam,
                                                @Nullable OnAccountActionResult callback) {
        final String cleanName = AccountIdentity.cleanDisplayUsername(rawNewUsername);
        final String localErr = AccountIdentity.validateUsernameLocally(cleanName);
        if (localErr != null) {
            boolean botHit = BotChallengerEngine.isReservedBotUsername(cleanName);
            if (callback != null) mainHandler.post(() -> callback.onResult(false, botHit, localErr));
            return;
        }

        final String newKey = AccountIdentity.normalizeUsernameKey(cleanName);
        final String oldKey = prefs.getClaimedUsernameKey().isEmpty()
                ? AccountIdentity.normalizeUsernameKey(prefs.getUserNickname())
                : prefs.getClaimedUsernameKey();

        final boolean usernameChanged = !newKey.equals(oldKey) || prefs.isUsernameClaimPending();

        if (!usernameChanged) {
            prefs.setLocalProfileId(newProfileId);
            prefs.setUserNickname(cleanName);
            prefs.setUserExam(newExam);
            syncNow(prefs.isSessionRunning(), false);
            if (callback != null) mainHandler.post(() -> callback.onResult(true, false, "Profile updated!"));
            return;
        }

        if (isUsernameTakenInLocalCache(cleanName, getCurrentAuthUid())) {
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
            refreshSyncStateInternal();
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(true, false, "Saved locally — username will verify when back online"));
            }
            return;
        }

        ensureSignedIn(() -> claimUniqueUsernameAtomic(cleanName, (claimed, takenByOther, errMsg) -> {
            if (!claimed) {
                if (callback != null) mainHandler.post(() -> callback.onResult(false, takenByOther, errMsg));
                return;
            }
            releaseOldUsernameIfOwned(oldKey, newKey);
            prefs.setLocalProfileId(newProfileId);
            prefs.setUserNickname(cleanName);
            prefs.setClaimedUsernameKey(newKey);
            prefs.setUsernameClaimPending(false);
            prefs.setUserExam(newExam);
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
        final String uid = getCurrentAuthUid();
        final String todayKey = PrefsManager.getTodayIstKey();
        if (uid.isEmpty() || firebaseDb == null) {
            if (callback != null) mainHandler.post(() -> callback.onPullDone(false, "Not signed in"));
            return;
        }
        if (!initialPullInFlight.compareAndSet(false, true)) {
            return;
        }

        currentSyncState = SyncState.SYNCING;
        notifyObservers();

        DatabaseReference userRoot = firebaseDb.getReference("users").child(uid);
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

                    if (!uid.equals(getCurrentAuthUid())) {
                        if (callback != null) mainHandler.post(() -> callback.onPullDone(false, "Session changed"));
                        return;
                    }

                    boolean restoredSomething = false;

                    DataSnapshot profileSnap = snapshot.child("profile");
                    if (profileSnap.exists()) {
                        String oldCloudName = profileSnap.child("name").getValue(String.class);
                        String oldCloudKey = AccountIdentity.normalizeUsernameKey(oldCloudName);
                        String newLocalKey = AccountIdentity.normalizeUsernameKey(prefs.getUserNickname());
                        applyProfileSnapshot(profileSnap, true, keepLocalChosenUsername);
                        if (keepLocalChosenUsername && !oldCloudKey.isEmpty() && !oldCloudKey.equals(newLocalKey)) {
                            releaseOldUsernameIfOwned(oldCloudKey, newLocalKey);
                        }
                        restoredSomething = true;
                    } else {
                        prefs.setProfileDirty(true);
                        prefs.setProfileUpdatedAtEpoch(System.currentTimeMillis() / 1000L);
                    }

                    DataSnapshot settingsSnap = snapshot.child("settings");
                    if (settingsSnap.exists()) {
                        applySettingsSnapshot(settingsSnap, true);
                        restoredSomething = true;
                    } else {
                        prefs.setSettingsDirty(true);
                        prefs.setSettingsUpdatedAtEpoch(System.currentTimeMillis() / 1000L);
                    }

                    DataSnapshot dailySnap = snapshot.child("daily").child(todayKey);
                    if (dailySnap.exists()) {
                        long serverSec = readLongSafe(dailySnap.child("todaySeconds").getValue(), 0L);
                        if (serverSec > 0L) {
                            prefs.applyCloudDailyTotal(todayKey, serverSec);
                            restoredSomething = true;
                        }
                    }

                    // Also restore verified support status if admin-verified in Firebase
                    DataSnapshot verifiedSnap = snapshot.child("verified_support");
                    if (verifiedSnap.exists()) {
                        long untilMs = readLongSafe(verifiedSnap.child("verifiedUntilMillis").getValue(), 0L);
                        int amt = (int) readLongSafe(verifiedSnap.child("amountInr").getValue(), 0L);
                        if (untilMs > System.currentTimeMillis() && amt >= SupportDeveloperManager.MIN_SUPPORT_AMOUNT_INR) {
                            prefs.saveVerifiedSupport(amt, untilMs, "cloud_verified");
                        }
                    }

                    prefs.markInitialCloudPullComplete(uid);
                    attachLiveListenersIfNeeded();
                    flushAllPendingToCloud(isLiveNow);

                    if (callback != null) {
                        final boolean restored = restoredSomething;
                        final long restoredSec = prefs.getTodayStudySeconds();
                        String doneMsg = restored
                                ? ("Cloud synced! (" + UsageStatsHelper.formatSecondsCompact(restoredSec) + " today)")
                                : "Profile & Cloud Save ready!";
                        mainHandler.post(() -> callback.onPullDone(restored, doneMsg));
                    }
                })
                .addOnFailureListener(e -> {
                    initialPullInFlight.set(false);
                    String raw = safeMsg(e).toLowerCase(Locale.US);
                    if (raw.contains("permission")) {
                        lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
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
                                ? "Queued — will auto-sync when connected"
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
            if (prefs.isUsernameClaimPending()) {
                final String pendingName = prefs.getUserNickname();
                claimUniqueUsernameAtomic(pendingName, (claimed, takenByOther, errMsg) -> {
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
        String uid = getCurrentAuthUid();
        if (uid.isEmpty()) return;
        if (!prefs.hasCompletedInitialCloudPull(uid)) {
            performInitialPullThenSync(isLiveNow, !prefs.isUsernameClaimPending() && prefs.isProfileDirty(), null);
            return;
        }
        attachLiveListenersIfNeeded();
        flushAllPendingToCloud(isLiveNow);
    }

    /**
     * Provides the initialized, authenticated FirebaseDatabase instance + `auth.uid` on demand.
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
                () -> mainHandler.post(() -> callback.onReady(firebaseDb, getCurrentAuthUid())),
                () -> mainHandler.post(() -> callback.onUnavailable("Could not connect to verification server."))
        );
    }

    public void syncProfileAndSettingsNow() {
        syncNow(prefs.isSessionRunning(), false);
    }

    private void flushAllPendingToCloud(boolean isLiveNow) {
        String uid = getCurrentAuthUid();
        if (uid.isEmpty() || firebaseDb == null || !prefs.hasCompletedInitialCloudPull(uid)) {
            return;
        }

        if (prefs.isProfileDirty() && !prefs.isUsernameClaimPending()) {
            pushProfileToCloud(uid);
        }
        if (prefs.isSettingsDirty()) {
            pushSettingsToCloud(uid);
        }
        flushUnsyncedDeltaAndMirror(uid, isLiveNow);
    }

    private void pushProfileToCloud(String uid) {
        final long nowEpoch = Math.max(prefs.getProfileUpdatedAtEpoch(), System.currentTimeMillis() / 1000L);
        String cleanName = AccountIdentity.cleanDisplayUsername(prefs.getUserNickname());
        if (AccountIdentity.validateUsernameLocally(cleanName) != null) {
            return;
        }

        // Strict ownership + zero email or email-hash fields
        Map<String, Object> profile = new HashMap<>();
        profile.put("ownerUid", uid);
        profile.put("profileId", prefs.getOrCreateLocalProfileId());
        profile.put("name", cleanName);
        profile.put("exam", prefs.getUserExam());
        profile.put("ghostMode", false);
        profile.put("updatedAtEpoch", nowEpoch);

        firebaseDb.getReference("users")
                .child(uid)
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

    private void pushSettingsToCloud(String uid) {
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
                .child(uid)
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

    private void flushUnsyncedDeltaAndMirror(String uid, boolean isLiveNow) {
        final String todayKey = PrefsManager.getTodayIstKey();
        final long deltaToCommit = prefs.getUnsyncedDeltaSeconds();

        if (deltaToCommit <= 0L) {
            mirrorChallengerEntry(uid, todayKey, prefs.getTodayStudySeconds(), isLiveNow);
            return;
        }

        if (!deltaTxInFlight.compareAndSet(false, true)) {
            return;
        }

        currentSyncState = SyncState.SYNCING;
        notifyObservers();

        DatabaseReference dailyNode = firebaseDb.getReference("users")
                .child(uid)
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

                    if (uid.equals(getCurrentAuthUid())) {
                        prefs.onCloudDeltaCommitted(todayKey, deltaToCommit, serverTotal);
                        dailyNode.child("lastUpdatedEpoch").setValue(System.currentTimeMillis() / 1000L);
                        mirrorChallengerEntry(uid, todayKey, serverTotal, isLiveNow);

                        if (prefs.getUnsyncedDeltaSeconds() > 0L && hasAnyInternetTransport()) {
                            flushUnsyncedDeltaAndMirror(uid, prefs.isSessionRunning());
                            return;
                        }
                    }
                    refreshSyncStateInternal();
                } else {
                    if (error != null) {
                        if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                            lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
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

    private void mirrorChallengerEntry(String uid, String todayKey, long serverTotalSeconds, boolean isLiveNow) {
        if (firebaseDb == null || uid.isEmpty() || prefs.isUsernameClaimPending()) return;

        String cleanName = AccountIdentity.cleanDisplayUsername(prefs.getUserNickname());
        if (AccountIdentity.validateUsernameLocally(cleanName) != null) return;

        DatabaseReference challengerRef = firebaseDb.getReference("app_challengers")
                .child(todayKey)
                .child(uid);

        long safeSeconds = Math.max(0L, Math.min(86400L, Math.max(serverTotalSeconds, prefs.getSyncedCloudSeconds())));
        Map<String, Object> payload = new HashMap<>();
        payload.put("ownerUid", uid);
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
            lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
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
        String uid = getCurrentAuthUid();
        String todayKey = PrefsManager.getTodayIstKey();
        if (firebaseDb == null || uid.isEmpty()) return;

        if (uid.equals(attachedUid)
                && todayKey.equals(attachedDateKey)
                && challengersListener != null
                && userDailyListener != null) {
            return;
        }

        detachAllListeners();
        attachedUid = uid;
        attachedDateKey = todayKey;

        userDailyRef = firebaseDb.getReference("users").child(uid).child("daily").child(todayKey);
        try {
            userDailyRef.keepSynced(true);
        } catch (Exception ignored) {
        }
        userDailyListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                firebaseSocketConnected = true;
                if (!uid.equals(getCurrentAuthUid())) return;
                long serverSec = readLongSafe(snapshot.child("todaySeconds").getValue(), -1L);
                if (serverSec >= 0L) {
                    prefs.applyCloudDailyTotal(todayKey, serverSec);
                }
                refreshSyncStateInternal();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                    lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
                }
                refreshSyncStateInternal();
            }
        };
        userDailyRef.addValueEventListener(userDailyListener);

        userProfileRef = firebaseDb.getReference("users").child(uid).child("profile");
        userProfileListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!uid.equals(getCurrentAuthUid()) || !snapshot.exists()) return;
                applyProfileSnapshot(snapshot, false, false);
                refreshSyncStateInternal();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
            }
        };
        userProfileRef.addValueEventListener(userProfileListener);

        userSettingsRef = firebaseDb.getReference("users").child(uid).child("settings");
        userSettingsListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!uid.equals(getCurrentAuthUid()) || !snapshot.exists()) return;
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
                String myUid = getCurrentAuthUid();
                String myProfileId = prefs.getOrCreateLocalProfileId();

                List<ChallengerEntry> fresh = new ArrayList<>();
                for (DataSnapshot child : snapshot.getChildren()) {
                    ChallengerEntry e = parseChallengerSnapshot(child, myUid, myProfileId);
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
                    lastSyncError = "Permission Denied: Publish v5.2.2 database.rules.json";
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
        boolean remoteWasGhost = Boolean.TRUE.equals(ghost);
        prefs.applyCloudProfile(profileId, name, exam, remoteWasGhost, rEpoch, keepLocalUsername);
        if (remoteWasGhost) {
            String uid = getCurrentAuthUid();
            if (!uid.isEmpty() && firebaseDb != null) {
                pushProfileToCloud(uid);
                mirrorChallengerEntry(uid, PrefsManager.getTodayIstKey(), prefs.getTodayStudySeconds(), prefs.isSessionRunning());
            }
        }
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

    private ChallengerEntry parseChallengerSnapshot(DataSnapshot child, String myUid, String myProfileId) {
        try {
            String rawName = child.child("name").getValue(String.class);
            if (rawName == null || rawName.trim().isEmpty()) return null;
            String safeName = rawName.contains("@") ? "Scholar" : rawName.trim();

            String entryUid = child.child("ownerUid").getValue(String.class);
            if (entryUid == null || entryUid.trim().isEmpty()) {
                entryUid = child.getKey();
            }
            String profileId = child.child("profileId").getValue(String.class);
            String exam = child.child("exam").getValue(String.class);
            long todaySec = readLongSafe(child.child("todaySeconds").getValue(), 0L);
            Boolean live = child.child("isLive").getValue(Boolean.class);
            long updated = readLongSafe(child.child("lastUpdatedEpoch").getValue(), 0L);

            boolean isMe = (!myUid.isEmpty() && myUid.equals(entryUid))
                    || (!myUid.isEmpty() && myUid.equals(child.getKey()))
                    || (profileId != null && !profileId.isEmpty() && profileId.equalsIgnoreCase(myProfileId));

            return new ChallengerEntry(
                    entryUid != null ? entryUid : child.getKey(),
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
        attachedUid = "";
        attachedDateKey = "";
    }

    // ==================== LOCAL OFFLINE PEERS CACHE ====================

    private void loadCachedRealUsers() {
        String todayKey = PrefsManager.getTodayIstKey();
        String raw = prefs.getCachedRealUsersJsonForDate(todayKey);
        if (raw == null || raw.isEmpty()) return;

        try {
            JSONArray arr = new JSONArray(raw);
            String myUid = getCurrentAuthUid();
            String myProfileId = prefs.getOrCreateLocalProfileId();
            List<ChallengerEntry> restored = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String id = o.optString("id", "u_" + i);
                String pid = o.optString("profileId", "");
                String name = o.optString("name", "Scholar");
                if (name.contains("@")) name = "Scholar";
                boolean isMe = (!myUid.isEmpty() && myUid.equals(id))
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
