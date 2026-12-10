package com.zenflip.focus;

public class ChallengerEntry {
    public String id;
    public String profileId;
    public String name;
    public String exam;
    public String source; // "app" or "bot"
    public long todaySeconds;
    public boolean isLive;
    public long lastUpdatedEpoch;
    public boolean isCurrentUser;
    public boolean isBot;

    public ChallengerEntry() {
    }

    public ChallengerEntry(String id, String profileId, String name, String exam, String source,
                           long todaySeconds, boolean isLive, long lastUpdatedEpoch,
                           boolean isCurrentUser, boolean isBot) {
        this.id = id;
        this.profileId = profileId != null ? profileId : "";
        this.name = name != null ? name : "Scholar";
        this.exam = exam != null ? exam : "General";
        this.source = source != null ? source : "app";
        this.todaySeconds = Math.max(0L, todaySeconds);
        this.isLive = isLive;
        this.lastUpdatedEpoch = lastUpdatedEpoch;
        this.isCurrentUser = isCurrentUser;
        this.isBot = isBot;
    }

    public long getLiveSeconds(long nowEpochSeconds) {
        if (isBot || isCurrentUser || !isLive || lastUpdatedEpoch <= 0L) {
            return Math.max(0L, todaySeconds);
        }
        long delta = Math.max(0L, nowEpochSeconds - lastUpdatedEpoch);
        // If remote user hasn't synced in > 20 min, treat as offline last progress
        if (delta > 1200L) {
            return Math.max(0L, todaySeconds);
        }
        return Math.min(86400L, Math.max(0L, todaySeconds) + delta);
    }

    public boolean isActivelyLive(long nowEpochSeconds) {
        if (!isLive) return false;
        if (isBot || isCurrentUser) return true;
        return lastUpdatedEpoch > 0L && (nowEpochSeconds - lastUpdatedEpoch) <= 1200L;
    }
}
