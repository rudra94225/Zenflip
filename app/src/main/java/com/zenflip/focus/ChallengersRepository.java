package com.zenflip.focus;

import android.content.Context;

import java.util.List;

/**
 * Unified Challengers & Cloud Sync Repository delegating to the process-wide CloudSyncManager.
 * All Firebase records are keyed by deterministic email accountKey (never random auth.uid).
 */
public class ChallengersRepository {

    public interface OnRealUsersUpdatedListener {
        void onRealUsersUpdated(List<ChallengerEntry> realUsers,
                                CloudSyncManager.SyncState syncState,
                                String syncStatusText);
    }

    private final CloudSyncManager syncManager;
    private CloudSyncManager.SyncObserver activeObserver;

    public ChallengersRepository(Context context) {
        this.syncManager = CloudSyncManager.getInstance(context);
    }

    public void startListening(OnRealUsersUpdatedListener listener) {
        stopListening();
        if (listener == null) return;
        activeObserver = listener::onRealUsersUpdated;
        syncManager.addObserver(activeObserver);
    }

    public void stopListening() {
        if (activeObserver != null) {
            syncManager.removeObserver(activeObserver);
            activeObserver = null;
        }
    }

    public void syncLocalUserStatus(boolean isLiveNow) {
        syncManager.syncNow(isLiveNow, false);
    }

    public void syncProfileAndSettings() {
        syncManager.syncProfileAndSettingsNow();
    }

    public CloudSyncManager getCloudSyncManager() {
        return syncManager;
    }
}
