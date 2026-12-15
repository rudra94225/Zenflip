package com.zenflip.focus;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

public class PrefsManager {
    private static final String PREFS_NAME = "zenflip_prefs_v2";

    private static final String KEY_BLOCKED_APPS = "blocked_apps";
    private static final String KEY_STUDY_CHANNELS = "study_channels";
    private static final String KEY_BLOCK_SHORTS = "block_shorts";
    private static final String KEY_BLOCK_REELS = "block_reels";

    // Offline YouTube Auto-Focus & Study Filter
    private static final String KEY_AUTO_FOCUS_YT = "auto_focus_edu_yt";
    private static final String KEY_BLOCK_NON_EDU_YT = "block_non_edu_yt";
    private static final String KEY_AUTO_FOCUS_ACTIVE = "auto_focus_active_now";
    private static final String KEY_AUTO_FOCUS_VIDEO_TITLE = "auto_focus_video_title";
    private static final String KEY_AUTO_YT_TODAY_SECONDS = "auto_yt_today_seconds";
    private static final String KEY_AUTO_YT_DATE_IST = "auto_yt_date_ist";

    private static final String KEY_ALWAYS_ACTIVE = "always_active";
    private static final String KEY_DEBUG_TOAST = "debug_toast";
    private static final String KEY_DEBUG_LAST_READ = "debug_last_read";
    private static final String KEY_DEFAULTS_V3_DONE = "social_defaults_initialized_v3";

    private static final String KEY_APP_LIMITS = "app_daily_limits_mins";

    // Session state
    private static final String KEY_SESSION_RUNNING = "session_running";
    private static final String KEY_MANUAL_SESSION_RUNNING = "manual_session_running";
    private static final String KEY_MODE_TIMER = "mode_is_timer";
    private static final String KEY_REMAINING_SECONDS = "remaining_seconds";
    private static final String KEY_TIMER_PRESET_SECONDS = "timer_preset_seconds";

    // Daily local study accumulation + Conflict-free Cloud Delta Tracking (IST midnight rollover)
    private static final String KEY_STUDY_DATE_IST = "study_date_ist";
    private static final String KEY_TODAY_STUDY_SECONDS = "today_study_seconds";
    private static final String KEY_SYNCED_CLOUD_SECONDS = "synced_cloud_seconds";
    private static final String KEY_UNSYNCED_DELTA_SECONDS = "unsynced_delta_seconds";

    // Unified Email Cloud Identity (Email stays strictly private on-device; never published)
    private static final String KEY_USER_EMAIL = "user_cloud_email";
    private static final String KEY_ACCOUNT_KEY = "user_account_key";
    private static final String KEY_LOCAL_PROFILE_ID = "local_profile_id";
    private static final String KEY_USER_NICKNAME = "user_nickname";
    private static final String KEY_CLAIMED_USERNAME_KEY = "claimed_username_key";
    private static final String KEY_USERNAME_CLAIM_PENDING = "username_claim_pending";
    private static final String KEY_USER_EXAM = "user_exam";
    private static final String KEY_GHOST_MODE = "ghost_mode";

    private static final String KEY_PROFILE_DIRTY = "cloud_profile_dirty";
    private static final String KEY_SETTINGS_DIRTY = "cloud_settings_dirty";
    private static final String KEY_PROFILE_UPDATED_EPOCH = "cloud_profile_updated_epoch";
    private static final String KEY_SETTINGS_UPDATED_EPOCH = "cloud_settings_updated_epoch";
    private static final String KEY_INITIAL_PULL_ACCOUNT = "cloud_initial_pull_account";

    // Optional manual Firebase Runtime Config
    private static final String KEY_FB_DB_URL = "firebase_db_url";
    private static final String KEY_FB_API_KEY = "firebase_api_key";

    // Offline Bot Schedules + Cached Real Peers
    private static final String KEY_BOT_SCHEDULE_DATE = "bot_schedule_date_ist";
    private static final String KEY_BOT_SCHEDULE_JSON = "bot_schedule_json";
    private static final String KEY_CACHED_USERS_DATE = "cached_real_users_date_ist";
    private static final String KEY_CACHED_USERS_JSON = "cached_real_users_json";

    // Post-sign-in Permissions Setup & Interactive Spotlight Tutorial flags
    private static final String KEY_PERMISSIONS_SETUP_DONE = "permissions_setup_done_v1";
    private static final String KEY_TUTORIAL_DONE = "spotlight_tutorial_done_v1";

    // In-App Auto-Updater & Verified Support Developer (v2 anti-cheat) flags
    private static final String KEY_LAST_UPDATE_CHECK_MS = "updater_last_check_ms";
    private static final String KEY_UPDATE_REMIND_NEXT_OPEN = "updater_remind_next_open";
    private static final String KEY_CUMULATIVE_FG_USAGE_MS = "support_cumulative_fg_ms";
    private static final String KEY_SUPPORT_PROMPT_DISMISSED = "support_prompt_dismissed_v1";
    private static final String KEY_SUPPORT_PAID_AT_MS = "support_paid_at_ms"; // Legacy unverified key (reset on v2 upgrade)

    private static final String KEY_SUPPORT_V2_MIGRATED = "support_v2_reset_unverified_done";
    private static final String KEY_VERIFIED_SUPPORT_UNTIL_MS = "support_verified_until_v2_ms";
    private static final String KEY_VERIFIED_SUPPORT_AMOUNT = "support_verified_amount_v2";
    private static final String KEY_VERIFIED_SUPPORT_RECEIPT_ID = "support_verified_receipt_v2";
    private static final String KEY_PENDING_PAY_REF = "support_pending_pay_ref";
    private static final String KEY_PENDING_PAY_AMOUNT = "support_pending_pay_amount";
    private static final String KEY_PENDING_PAY_START_MS = "support_pending_pay_start_ms";

    private final SharedPreferences prefs;

    public PrefsManager(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        clearLegacyGhostModeIfEnabled();
    }

    /**
     * Ghost Mode was removed: immediately force-disables it for any existing user who had it enabled
     * and marks their profile dirty so Firebase RTDB and the public Challengers board heal automatically.
     */
    public synchronized void clearLegacyGhostModeIfEnabled() {
        if (prefs.getBoolean(KEY_GHOST_MODE, false)) {
            prefs.edit()
                    .putBoolean(KEY_GHOST_MODE, false)
                    .putBoolean(KEY_PROFILE_DIRTY, true)
                    .putLong(KEY_PROFILE_UPDATED_EPOCH, System.currentTimeMillis() / 1000L)
                    .apply();
        }
    }

    public static String getTodayIstKey() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("Asia/Kolkata"));
        return sdf.format(new Date());
    }

    // ==================== UNIFIED PRIVATE EMAIL + UNIQUE USERNAME IDENTITY ====================

    public boolean hasUserEmail() {
        return !getUserEmail().isEmpty() && !getAccountKey().isEmpty();
    }

    public boolean hasCompletedOnboarding() {
        if (!hasUserEmail()) return false;
        String nick = prefs.getString(KEY_USER_NICKNAME, "").trim();
        return AccountIdentity.validateUsernameLocally(nick) == null;
    }

    public String getUserEmail() {
        return prefs.getString(KEY_USER_EMAIL, "").trim();
    }

    public String getAccountKey() {
        String key = prefs.getString(KEY_ACCOUNT_KEY, "").trim();
        if (!key.isEmpty()) return key;
        String email = getUserEmail();
        if (!email.isEmpty()) {
            String derived = AccountIdentity.deriveAccountKey(email);
            prefs.edit().putString(KEY_ACCOUNT_KEY, derived).apply();
            return derived;
        }
        return "";
    }

    public String getClaimedUsernameKey() {
        return prefs.getString(KEY_CLAIMED_USERNAME_KEY, "").trim();
    }

    public void setClaimedUsernameKey(String usernameKey) {
        prefs.edit().putString(KEY_CLAIMED_USERNAME_KEY, usernameKey == null ? "" : usernameKey.trim()).apply();
    }

    public boolean isUsernameClaimPending() {
        return prefs.getBoolean(KEY_USERNAME_CLAIM_PENDING, false);
    }

    public void setUsernameClaimPending(boolean pending) {
        prefs.edit().putBoolean(KEY_USERNAME_CLAIM_PENDING, pending).apply();
    }

    /**
     * Links an email address + validated unique display username.
     * NEVER derives a public username from the email prefix.
     */
    public synchronized void setLinkedAccount(String rawEmail,
                                              String rawUsername,
                                              boolean resetLocalProgressForSwitch,
                                              boolean claimConfirmedOnServer) {
        String normEmail = AccountIdentity.normalizeEmail(rawEmail);
        if (!AccountIdentity.isValidEmail(normEmail)) return;

        String cleanName = AccountIdentity.cleanDisplayUsername(rawUsername);
        String nameKey = AccountIdentity.normalizeUsernameKey(cleanName);

        String oldEmail = getUserEmail();
        String newAccountKey = AccountIdentity.deriveAccountKey(normEmail);
        String defaultProfileId = AccountIdentity.deriveDefaultProfileId(normEmail);
        boolean isDifferentAccount = !normEmail.equals(oldEmail);

        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_USER_EMAIL, normEmail);
        ed.putString(KEY_ACCOUNT_KEY, newAccountKey);

        if (isDifferentAccount || resetLocalProgressForSwitch) {
            ed.putString(KEY_LOCAL_PROFILE_ID, defaultProfileId);
            ed.putString(KEY_USER_EXAM, "Boards");
            ed.putBoolean(KEY_GHOST_MODE, false);

            ed.putString(KEY_STUDY_DATE_IST, getTodayIstKey());
            ed.putLong(KEY_TODAY_STUDY_SECONDS, 0L);
            ed.putLong(KEY_SYNCED_CLOUD_SECONDS, 0L);
            ed.putLong(KEY_UNSYNCED_DELTA_SECONDS, 0L);
            ed.putLong(KEY_AUTO_YT_TODAY_SECONDS, 0L);

            ed.putBoolean(KEY_PROFILE_DIRTY, !cleanName.isEmpty());
            ed.putBoolean(KEY_SETTINGS_DIRTY, false);
            ed.putLong(KEY_PROFILE_UPDATED_EPOCH, !cleanName.isEmpty() ? (System.currentTimeMillis() / 1000L) : 0L);
            ed.putLong(KEY_SETTINGS_UPDATED_EPOCH, 0L);
            ed.putString(KEY_INITIAL_PULL_ACCOUNT, "");
        } else if (prefs.getString(KEY_LOCAL_PROFILE_ID, "").trim().isEmpty()) {
            ed.putString(KEY_LOCAL_PROFILE_ID, defaultProfileId);
        }

        if (!cleanName.isEmpty()) {
            ed.putString(KEY_USER_NICKNAME, cleanName);
            ed.putBoolean(KEY_PROFILE_DIRTY, true);
            ed.putLong(KEY_PROFILE_UPDATED_EPOCH, System.currentTimeMillis() / 1000L);
            if (claimConfirmedOnServer) {
                ed.putString(KEY_CLAIMED_USERNAME_KEY, nameKey);
                ed.putBoolean(KEY_USERNAME_CLAIM_PENDING, false);
            } else {
                ed.putBoolean(KEY_USERNAME_CLAIM_PENDING, true);
            }
        }
        ed.apply();
    }

    public boolean hasCompletedInitialCloudPull() {
        String key = getAccountKey();
        return !key.isEmpty() && key.equals(prefs.getString(KEY_INITIAL_PULL_ACCOUNT, ""));
    }

    public boolean hasCompletedInitialCloudPull(String authUid) {
        return authUid != null && !authUid.isEmpty()
                && authUid.equals(prefs.getString(KEY_INITIAL_PULL_ACCOUNT, ""));
    }

    public void markInitialCloudPullComplete(String accountKey) {
        if (accountKey == null || accountKey.isEmpty()) return;
        prefs.edit().putString(KEY_INITIAL_PULL_ACCOUNT, accountKey).apply();
    }

    public boolean isProfileDirty() {
        return prefs.getBoolean(KEY_PROFILE_DIRTY, false);
    }

    public void setProfileDirty(boolean dirty) {
        prefs.edit().putBoolean(KEY_PROFILE_DIRTY, dirty).apply();
    }

    public long getProfileUpdatedAtEpoch() {
        return prefs.getLong(KEY_PROFILE_UPDATED_EPOCH, 0L);
    }

    public void setProfileUpdatedAtEpoch(long epoch) {
        prefs.edit().putLong(KEY_PROFILE_UPDATED_EPOCH, epoch).apply();
    }

    public boolean isSettingsDirty() {
        return prefs.getBoolean(KEY_SETTINGS_DIRTY, false);
    }

    public void setSettingsDirty(boolean dirty) {
        prefs.edit().putBoolean(KEY_SETTINGS_DIRTY, dirty).apply();
    }

    public long getSettingsUpdatedAtEpoch() {
        return prefs.getLong(KEY_SETTINGS_UPDATED_EPOCH, 0L);
    }

    public void setSettingsUpdatedAtEpoch(long epoch) {
        prefs.edit().putLong(KEY_SETTINGS_UPDATED_EPOCH, epoch).apply();
    }

    private void markSettingsModifiedLocally() {
        prefs.edit()
                .putBoolean(KEY_SETTINGS_DIRTY, true)
                .putLong(KEY_SETTINGS_UPDATED_EPOCH, System.currentTimeMillis() / 1000L)
                .apply();
    }

    private void markProfileModifiedLocally() {
        prefs.edit()
                .putBoolean(KEY_PROFILE_DIRTY, true)
                .putLong(KEY_PROFILE_UPDATED_EPOCH, System.currentTimeMillis() / 1000L)
                .apply();
    }

    // ==================== CONFLICT-FREE DAILY PROGRESS & DELTA QUEUE ====================

    private synchronized void ensureTodayDateRolledOver() {
        String today = getTodayIstKey();
        String savedDate = prefs.getString(KEY_STUDY_DATE_IST, "");
        if (!today.equals(savedDate)) {
            prefs.edit()
                    .putString(KEY_STUDY_DATE_IST, today)
                    .putLong(KEY_TODAY_STUDY_SECONDS, 0L)
                    .putLong(KEY_SYNCED_CLOUD_SECONDS, 0L)
                    .putLong(KEY_UNSYNCED_DELTA_SECONDS, 0L)
                    .apply();
        }
    }

    public synchronized long getTodayStudySeconds() {
        ensureTodayDateRolledOver();
        long stored = prefs.getLong(KEY_TODAY_STUDY_SECONDS, 0L);
        long computed = Math.min(86400L, getSyncedCloudSeconds() + getUnsyncedDeltaSeconds());
        return Math.max(stored, computed);
    }

    public synchronized long getSyncedCloudSeconds() {
        ensureTodayDateRolledOver();
        return prefs.getLong(KEY_SYNCED_CLOUD_SECONDS, 0L);
    }

    public synchronized long getUnsyncedDeltaSeconds() {
        ensureTodayDateRolledOver();
        return prefs.getLong(KEY_UNSYNCED_DELTA_SECONDS, 0L);
    }

    public synchronized void incrementTodayStudySeconds(long delta) {
        if (delta <= 0L) return;
        ensureTodayDateRolledOver();
        long prevSynced = prefs.getLong(KEY_SYNCED_CLOUD_SECONDS, 0L);
        long prevUnsynced = prefs.getLong(KEY_UNSYNCED_DELTA_SECONDS, 0L);
        long nextUnsynced = Math.min(86400L, prevUnsynced + delta);
        long nextTotal = Math.min(86400L, Math.max(prefs.getLong(KEY_TODAY_STUDY_SECONDS, 0L) + delta, prevSynced + nextUnsynced));

        prefs.edit()
                .putString(KEY_STUDY_DATE_IST, getTodayIstKey())
                .putLong(KEY_UNSYNCED_DELTA_SECONDS, nextUnsynced)
                .putLong(KEY_TODAY_STUDY_SECONDS, nextTotal)
                .apply();
    }

    public synchronized void onCloudDeltaCommitted(String dateKey, long committedDelta, long serverTotal) {
        if (!getTodayIstKey().equals(dateKey)) return;
        ensureTodayDateRolledOver();
        long currentUnsynced = prefs.getLong(KEY_UNSYNCED_DELTA_SECONDS, 0L);
        long remainingUnsynced = Math.max(0L, currentUnsynced - Math.max(0L, committedDelta));
        long safeServer = Math.max(0L, Math.min(86400L, serverTotal));
        long mergedDisplay = Math.min(86400L, safeServer + remainingUnsynced);

        prefs.edit()
                .putLong(KEY_SYNCED_CLOUD_SECONDS, safeServer)
                .putLong(KEY_UNSYNCED_DELTA_SECONDS, remainingUnsynced)
                .putLong(KEY_TODAY_STUDY_SECONDS, mergedDisplay)
                .apply();
    }

    public synchronized void applyCloudDailyTotal(String dateKey, long serverTotal) {
        if (!getTodayIstKey().equals(dateKey)) return;
        ensureTodayDateRolledOver();
        long safeServer = Math.max(0L, Math.min(86400L, serverTotal));
        long prevSynced = prefs.getLong(KEY_SYNCED_CLOUD_SECONDS, 0L);
        long bestServer = Math.max(prevSynced, safeServer);
        long unsynced = prefs.getLong(KEY_UNSYNCED_DELTA_SECONDS, 0L);
        long mergedDisplay = Math.min(86400L, bestServer + unsynced);

        prefs.edit()
                .putLong(KEY_SYNCED_CLOUD_SECONDS, bestServer)
                .putLong(KEY_TODAY_STUDY_SECONDS, mergedDisplay)
                .apply();
    }

    // ==================== CLOUD PROFILE & SETTINGS MERGE HELPERS ====================

    public synchronized void applyCloudProfile(String profileId, String name, String exam,
                                               boolean remoteWasGhost, long updatedAtEpoch,
                                               boolean keepLocalUsername) {
        SharedPreferences.Editor ed = prefs.edit();
        if (profileId != null && !profileId.trim().isEmpty()) {
            ed.putString(KEY_LOCAL_PROFILE_ID, profileId.trim().toUpperCase(Locale.US));
        }
        if (!keepLocalUsername && name != null && AccountIdentity.validateUsernameLocally(name) == null) {
            String clean = AccountIdentity.cleanDisplayUsername(name);
            ed.putString(KEY_USER_NICKNAME, clean);
            ed.putString(KEY_CLAIMED_USERNAME_KEY, AccountIdentity.normalizeUsernameKey(clean));
            ed.putBoolean(KEY_USERNAME_CLAIM_PENDING, false);
        }
        if (exam != null && !exam.trim().isEmpty()) {
            ed.putString(KEY_USER_EXAM, exam.trim());
        }
        // Ghost Mode removed: always force false locally and schedule cloud heal if remote still had true
        ed.putBoolean(KEY_GHOST_MODE, false);
        if (!keepLocalUsername && !remoteWasGhost) {
            ed.putBoolean(KEY_PROFILE_DIRTY, false);
            ed.putLong(KEY_PROFILE_UPDATED_EPOCH, updatedAtEpoch);
        } else {
            ed.putBoolean(KEY_PROFILE_DIRTY, true);
            ed.putLong(KEY_PROFILE_UPDATED_EPOCH, Math.max(updatedAtEpoch + 1L, System.currentTimeMillis() / 1000L));
        }
        ed.apply();
    }

    public synchronized void applyCloudSettings(long timerPresetSeconds,
                                                boolean isTimerMode,
                                                boolean alwaysActive,
                                                boolean blockShorts,
                                                boolean blockReels,
                                                boolean ytStudyMode,
                                                Boolean autoFocusOpt,
                                                Boolean blockNonEduOpt,
                                                List<String> studyChannels,
                                                long updatedAtEpoch) {
        SharedPreferences.Editor ed = prefs.edit();
        long safePreset = Math.max(60L, Math.min(86400L, timerPresetSeconds));
        ed.putLong(KEY_TIMER_PRESET_SECONDS, safePreset);
        ed.putBoolean(KEY_MODE_TIMER, isTimerMode);
        if (!isSessionRunning()) {
            ed.putLong(KEY_REMAINING_SECONDS, isTimerMode ? safePreset : 0L);
        }
        ed.putBoolean(KEY_ALWAYS_ACTIVE, alwaysActive);
        ed.putBoolean(KEY_BLOCK_SHORTS, blockShorts);
        ed.putBoolean(KEY_BLOCK_REELS, blockReels);
        if (autoFocusOpt != null) {
            ed.putBoolean(KEY_AUTO_FOCUS_YT, autoFocusOpt);
        } else {
            ed.putBoolean(KEY_AUTO_FOCUS_YT, ytStudyMode);
        }
        if (blockNonEduOpt != null) {
            ed.putBoolean(KEY_BLOCK_NON_EDU_YT, blockNonEduOpt);
        } else {
            ed.putBoolean(KEY_BLOCK_NON_EDU_YT, ytStudyMode);
        }
        if (studyChannels != null) {
            Set<String> set = new HashSet<>();
            for (String ch : studyChannels) {
                if (ch != null && !ch.trim().isEmpty()) {
                    set.add(ch.trim());
                }
            }
            ed.putStringSet(KEY_STUDY_CHANNELS, set);
        }
        ed.putBoolean(KEY_SETTINGS_DIRTY, false);
        ed.putLong(KEY_SETTINGS_UPDATED_EPOCH, updatedAtEpoch);
        ed.apply();
    }

    // ==================== EXISTING APP PREFERENCES ====================

    public boolean isDefaultsV3Initialized() {
        return prefs.getBoolean(KEY_DEFAULTS_V3_DONE, false);
    }

    public void setDefaultsV3Initialized(boolean done) {
        prefs.edit().putBoolean(KEY_DEFAULTS_V3_DONE, done).apply();
    }

    public Set<String> getBlockedApps() {
        return new HashSet<>(prefs.getStringSet(KEY_BLOCKED_APPS, Collections.emptySet()));
    }

    public void setBlockedApps(Set<String> pkgs) {
        prefs.edit().putStringSet(KEY_BLOCKED_APPS, new HashSet<>(pkgs)).apply();
    }

    public void setAppBlocked(String pkg, boolean blocked) {
        Set<String> set = getBlockedApps();
        if (blocked) set.add(pkg);
        else set.remove(pkg);
        prefs.edit().putStringSet(KEY_BLOCKED_APPS, set).apply();
    }

    public Map<String, Integer> getAppDailyLimitsMinutes() {
        Map<String, Integer> map = new HashMap<>();
        Set<String> raw = prefs.getStringSet(KEY_APP_LIMITS, Collections.emptySet());
        for (String entry : raw) {
            int sep = entry.indexOf('=');
            if (sep > 0 && sep < entry.length() - 1) {
                try {
                    String pkg = entry.substring(0, sep);
                    int mins = Integer.parseInt(entry.substring(sep + 1));
                    if (mins > 0) map.put(pkg, mins);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return map;
    }

    public int getAppDailyLimitMinutes(String pkg) {
        Integer v = getAppDailyLimitsMinutes().get(pkg);
        return v == null ? 0 : v;
    }

    public void setAppDailyLimitMinutes(String pkg, int minutes) {
        Map<String, Integer> map = getAppDailyLimitsMinutes();
        if (minutes <= 0) map.remove(pkg);
        else map.put(pkg, minutes);
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            out.add(e.getKey() + "=" + e.getValue());
        }
        prefs.edit().putStringSet(KEY_APP_LIMITS, out).apply();
    }

    public List<String> getStudyChannels() {
        Set<String> set = prefs.getStringSet(KEY_STUDY_CHANNELS, Collections.emptySet());
        List<String> list = new ArrayList<>(set);
        Collections.sort(list, String.CASE_INSENSITIVE_ORDER);
        return list;
    }

    public void addStudyChannel(String channel) {
        String trimmed = channel == null ? "" : channel.trim();
        if (trimmed.isEmpty()) return;
        Set<String> set = new HashSet<>(prefs.getStringSet(KEY_STUDY_CHANNELS, Collections.emptySet()));
        set.add(trimmed);
        prefs.edit().putStringSet(KEY_STUDY_CHANNELS, set).apply();
        markSettingsModifiedLocally();
    }

    public void removeStudyChannel(String channel) {
        Set<String> set = new HashSet<>(prefs.getStringSet(KEY_STUDY_CHANNELS, Collections.emptySet()));
        set.remove(channel);
        prefs.edit().putStringSet(KEY_STUDY_CHANNELS, set).apply();
        markSettingsModifiedLocally();
    }

    public boolean isBlockShorts() {
        return prefs.getBoolean(KEY_BLOCK_SHORTS, true);
    }

    public void setBlockShorts(boolean enabled) {
        prefs.edit().putBoolean(KEY_BLOCK_SHORTS, enabled).apply();
        markSettingsModifiedLocally();
    }

    public boolean isBlockReels() {
        return prefs.getBoolean(KEY_BLOCK_REELS, true);
    }

    public void setBlockReels(boolean enabled) {
        prefs.edit().putBoolean(KEY_BLOCK_REELS, enabled).apply();
        markSettingsModifiedLocally();
    }

    public boolean isAutoFocusOnEduYt() {
        return prefs.getBoolean(KEY_AUTO_FOCUS_YT, true);
    }

    public void setAutoFocusOnEduYt(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_FOCUS_YT, enabled).apply();
        markSettingsModifiedLocally();
    }

    public boolean isBlockNonEduYt() {
        return prefs.getBoolean(KEY_BLOCK_NON_EDU_YT, true);
    }

    public void setBlockNonEduYt(boolean enabled) {
        prefs.edit().putBoolean(KEY_BLOCK_NON_EDU_YT, enabled).apply();
        markSettingsModifiedLocally();
    }

    public boolean isYtStudyModeCombined() {
        return isAutoFocusOnEduYt() || isBlockNonEduYt();
    }

    public boolean isAutoFocusActive() {
        return prefs.getBoolean(KEY_AUTO_FOCUS_ACTIVE, false);
    }

    public void setAutoFocusActive(boolean active) {
        prefs.edit().putBoolean(KEY_AUTO_FOCUS_ACTIVE, active).apply();
    }

    public String getAutoFocusVideoTitle() {
        return prefs.getString(KEY_AUTO_FOCUS_VIDEO_TITLE, "");
    }

    public void setAutoFocusVideoTitle(String title) {
        prefs.edit().putString(KEY_AUTO_FOCUS_VIDEO_TITLE, title == null ? "" : title.trim()).apply();
    }

    public long getAutoYtTodaySeconds() {
        String today = getTodayIstKey();
        String savedDate = prefs.getString(KEY_AUTO_YT_DATE_IST, "");
        if (!today.equals(savedDate)) {
            prefs.edit()
                    .putString(KEY_AUTO_YT_DATE_IST, today)
                    .putLong(KEY_AUTO_YT_TODAY_SECONDS, 0L)
                    .apply();
            return 0L;
        }
        return prefs.getLong(KEY_AUTO_YT_TODAY_SECONDS, 0L);
    }

    public void incrementAutoYtTodaySeconds(long delta) {
        if (delta <= 0) return;
        long current = getAutoYtTodaySeconds();
        prefs.edit()
                .putString(KEY_AUTO_YT_DATE_IST, getTodayIstKey())
                .putLong(KEY_AUTO_YT_TODAY_SECONDS, Math.min(86400L, current + delta))
                .apply();
    }

    public boolean isAlwaysActive() {
        return prefs.getBoolean(KEY_ALWAYS_ACTIVE, true);
    }

    public void setAlwaysActive(boolean enabled) {
        prefs.edit().putBoolean(KEY_ALWAYS_ACTIVE, enabled).apply();
        markSettingsModifiedLocally();
    }

    public boolean isDebugToast() {
        return prefs.getBoolean(KEY_DEBUG_TOAST, false);
    }

    public void setDebugToast(boolean enabled) {
        prefs.edit().putBoolean(KEY_DEBUG_TOAST, enabled).apply();
    }

    public String getDebugLastRead() {
        return prefs.getString(KEY_DEBUG_LAST_READ, "");
    }

    public void setDebugLastRead(String text) {
        prefs.edit().putString(KEY_DEBUG_LAST_READ, text == null ? "" : text).apply();
    }

    public boolean isSessionRunning() {
        return prefs.getBoolean(KEY_SESSION_RUNNING, false);
    }

    public void setSessionRunning(boolean running) {
        prefs.edit().putBoolean(KEY_SESSION_RUNNING, running).apply();
    }

    public boolean isManualSessionRunning() {
        return prefs.getBoolean(KEY_MANUAL_SESSION_RUNNING, false);
    }

    public void setManualSessionRunning(boolean manual) {
        prefs.edit().putBoolean(KEY_MANUAL_SESSION_RUNNING, manual).apply();
    }

    public boolean isTimerMode() {
        return prefs.getBoolean(KEY_MODE_TIMER, true);
    }

    public void setTimerMode(boolean isTimer) {
        prefs.edit().putBoolean(KEY_MODE_TIMER, isTimer).apply();
        markSettingsModifiedLocally();
    }

    public long getCurrentSeconds() {
        return prefs.getLong(KEY_REMAINING_SECONDS, getTimerPresetSeconds());
    }

    public void setCurrentSeconds(long seconds) {
        prefs.edit().putLong(KEY_REMAINING_SECONDS, Math.max(0L, seconds)).apply();
    }

    public long getTimerPresetSeconds() {
        return prefs.getLong(KEY_TIMER_PRESET_SECONDS, 50L * 60L);
    }

    public void setTimerPresetSeconds(long seconds) {
        prefs.edit().putLong(KEY_TIMER_PRESET_SECONDS, Math.max(60L, seconds)).apply();
        markSettingsModifiedLocally();
    }

    public boolean isShieldEnforcedNow() {
        return isAlwaysActive() || isSessionRunning();
    }

    public String getOrCreateLocalProfileId() {
        String existing = prefs.getString(KEY_LOCAL_PROFILE_ID, "");
        if (existing != null && !existing.trim().isEmpty()) {
            return existing;
        }
        String email = getUserEmail();
        String derived = email.isEmpty() ? "ZF-000000" : AccountIdentity.deriveDefaultProfileId(email);
        if (!email.isEmpty()) {
            prefs.edit().putString(KEY_LOCAL_PROFILE_ID, derived).apply();
        }
        return derived;
    }

    public void setLocalProfileId(String id) {
        String clean = id == null ? "" : id.trim().toUpperCase(Locale.US).replaceAll("[^A-Z0-9_-]", "");
        if (clean.length() < 3) return;
        if (clean.length() > 16) clean = clean.substring(0, 16);
        prefs.edit().putString(KEY_LOCAL_PROFILE_ID, clean).apply();
        markProfileModifiedLocally();
    }

    public String getUserNickname() {
        String stored = prefs.getString(KEY_USER_NICKNAME, "").trim();
        return stored.isEmpty() ? "Zen Scholar" : stored;
    }

    public void setUserNickname(String name) {
        String clean = AccountIdentity.cleanDisplayUsername(name);
        if (clean.length() < 3) return;
        prefs.edit().putString(KEY_USER_NICKNAME, clean).apply();
        markProfileModifiedLocally();
    }

    public String getUserExam() {
        return prefs.getString(KEY_USER_EXAM, "Boards");
    }

    public void setUserExam(String exam) {
        prefs.edit().putString(KEY_USER_EXAM, exam == null ? "General" : exam).apply();
        markProfileModifiedLocally();
    }

    public String getFirebaseDbUrl() {
        return prefs.getString(KEY_FB_DB_URL, "").trim();
    }

    public String getFirebaseApiKey() {
        return prefs.getString(KEY_FB_API_KEY, "").trim();
    }

    public void setFirebaseManualConfig(String dbUrl, String apiKey) {
        prefs.edit()
                .putString(KEY_FB_DB_URL, dbUrl == null ? "" : dbUrl.trim())
                .putString(KEY_FB_API_KEY, apiKey == null ? "" : apiKey.trim())
                .apply();
    }

    public String getBotScheduleJsonForDate(String dateKey) {
        String savedDate = prefs.getString(KEY_BOT_SCHEDULE_DATE, "");
        if (!dateKey.equals(savedDate)) return "";
        return prefs.getString(KEY_BOT_SCHEDULE_JSON, "");
    }

    public void saveBotScheduleJson(String dateKey, String json) {
        prefs.edit()
                .putString(KEY_BOT_SCHEDULE_DATE, dateKey)
                .putString(KEY_BOT_SCHEDULE_JSON, json)
                .apply();
    }

    public String getCachedRealUsersJsonForDate(String dateKey) {
        String savedDate = prefs.getString(KEY_CACHED_USERS_DATE, "");
        if (!dateKey.equals(savedDate)) return "";
        return prefs.getString(KEY_CACHED_USERS_JSON, "");
    }

    public void saveCachedRealUsersJson(String dateKey, String json) {
        prefs.edit()
                .putString(KEY_CACHED_USERS_DATE, dateKey)
                .putString(KEY_CACHED_USERS_JSON, json)
                .apply();
    }

    // ==================== PERMISSIONS SETUP & INTERACTIVE TUTORIAL ====================

    public boolean hasCompletedPermissionsSetup() {
        return prefs.getBoolean(KEY_PERMISSIONS_SETUP_DONE, false);
    }

    public void setPermissionsSetupCompleted(boolean done) {
        prefs.edit().putBoolean(KEY_PERMISSIONS_SETUP_DONE, done).apply();
    }

    public boolean hasCompletedTutorial() {
        return prefs.getBoolean(KEY_TUTORIAL_DONE, false);
    }

    public void setTutorialCompleted(boolean done) {
        prefs.edit().putBoolean(KEY_TUTORIAL_DONE, done).apply();
    }

    // ==================== IN-APP AUTO-UPDATER & VERIFIED SUPPORT DEVELOPER ====================

    public long getLastUpdateCheckMillis() {
        return prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L);
    }

    public void setLastUpdateCheckMillis(long millis) {
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, millis).apply();
    }

    public boolean isUpdateRemindOnNextOpen() {
        return prefs.getBoolean(KEY_UPDATE_REMIND_NEXT_OPEN, false);
    }

    public void setUpdateRemindOnNextOpen(boolean remind) {
        prefs.edit().putBoolean(KEY_UPDATE_REMIND_NEXT_OPEN, remind).apply();
    }

    public synchronized long getCumulativeForegroundUsageMs() {
        return prefs.getLong(KEY_CUMULATIVE_FG_USAGE_MS, 0L);
    }

    public synchronized void addCumulativeForegroundUsageMs(long deltaMs) {
        if (deltaMs <= 0L) return;
        long next = prefs.getLong(KEY_CUMULATIVE_FG_USAGE_MS, 0L) + deltaMs;
        prefs.edit().putLong(KEY_CUMULATIVE_FG_USAGE_MS, next).apply();
    }

    public boolean isSupportPromptDismissed() {
        return prefs.getBoolean(KEY_SUPPORT_PROMPT_DISMISSED, false);
    }

    public void setSupportPromptDismissed(boolean dismissed) {
        prefs.edit().putBoolean(KEY_SUPPORT_PROMPT_DISMISSED, dismissed).apply();
    }

    /**
     * One-time upgrade migration: clears the legacy self-reported "I've completed payment" flag
     * so every user who previously tapped that honor-system button sees Support Developer again.
     */
    public synchronized void migrateLegacyUnverifiedSupportOnce() {
        if (prefs.getBoolean(KEY_SUPPORT_V2_MIGRATED, false)) return;
        boolean hadLegacyClick = prefs.getLong(KEY_SUPPORT_PAID_AT_MS, 0L) > 0L;
        SharedPreferences.Editor ed = prefs.edit();
        ed.remove(KEY_SUPPORT_PAID_AT_MS);
        if (hadLegacyClick) {
            // Bring back both the manual entry and auto-prompt eligibility for users who clicked old self-confirm
            ed.putBoolean(KEY_SUPPORT_PROMPT_DISMISSED, false);
        }
        ed.putBoolean(KEY_SUPPORT_V2_MIGRATED, true);
        ed.apply();
    }

    public long getVerifiedSupportUntilMillis() {
        return prefs.getLong(KEY_VERIFIED_SUPPORT_UNTIL_MS, 0L);
    }

    public int getVerifiedSupportAmountInr() {
        return prefs.getInt(KEY_VERIFIED_SUPPORT_AMOUNT, 0);
    }

    public String getVerifiedSupportReceiptId() {
        return prefs.getString(KEY_VERIFIED_SUPPORT_RECEIPT_ID, "");
    }

    public synchronized void saveVerifiedSupport(int verifiedAmountInr, long hideUntilMillis, String receiptId) {
        long bestUntil = Math.max(getVerifiedSupportUntilMillis(), hideUntilMillis);
        prefs.edit()
                .putLong(KEY_VERIFIED_SUPPORT_UNTIL_MS, bestUntil)
                .putInt(KEY_VERIFIED_SUPPORT_AMOUNT, Math.max(0, verifiedAmountInr))
                .putString(KEY_VERIFIED_SUPPORT_RECEIPT_ID, receiptId == null ? "" : receiptId)
                .putBoolean(KEY_SUPPORT_PROMPT_DISMISSED, true)
                .remove(KEY_PENDING_PAY_REF)
                .remove(KEY_PENDING_PAY_AMOUNT)
                .remove(KEY_PENDING_PAY_START_MS)
                .apply();
    }

    public synchronized void savePendingPaymentSession(String refCode, int amountInr, long startMillis) {
        prefs.edit()
                .putString(KEY_PENDING_PAY_REF, refCode == null ? "" : refCode)
                .putInt(KEY_PENDING_PAY_AMOUNT, amountInr)
                .putLong(KEY_PENDING_PAY_START_MS, startMillis)
                .apply();
    }

    public String getPendingPaymentRef() {
        return prefs.getString(KEY_PENDING_PAY_REF, "");
    }

    public int getPendingPaymentAmount() {
        return prefs.getInt(KEY_PENDING_PAY_AMOUNT, 0);
    }

    public long getPendingPaymentStartMillis() {
        return prefs.getLong(KEY_PENDING_PAY_START_MS, 0L);
    }

    public synchronized void clearPendingPaymentSession() {
        prefs.edit()
                .remove(KEY_PENDING_PAY_REF)
                .remove(KEY_PENDING_PAY_AMOUNT)
                .remove(KEY_PENDING_PAY_START_MS)
                .apply();
    }
}
