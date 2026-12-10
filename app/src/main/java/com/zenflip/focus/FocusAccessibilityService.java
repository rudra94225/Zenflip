package com.zenflip.focus;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ZenFlip Focus Shield + Instant Offline YouTube Auto-Focus Engine:
 * - Strictly gated by Always Active Shield OR active Focus Mode (prefs.isShieldEnforcedNow())
 * - Zero-delay offline & online educational YouTube classification (starts Auto-Focus immediately on EDU)
 * - Turns Focus Mode completely OFF when leaving YouTube and commits exact elapsed time to today's total & rank
 * - On NON-EDU YouTube videos: displays detailed explanation overlay with CONTINUE button that
 *   closes the video completely (killing internal miniplayer & preventing PiP) and opens a fresh YouTube Home page
 */
public class FocusAccessibilityService extends AccessibilityService {

    private static final long ACTION_COOLDOWN_MS = 1200L;
    private static final long IG_REELS_DEBOUNCE_MS = 2000L;
    private static final long YT_HEARTBEAT_MS = 350L;
    private static final long YT_EVENT_THROTTLE_MS = 180L;
    private static final long YT_NON_EDU_GRACE_NO_CHANNEL_MS = 900L;
    private static final long YT_NON_EDU_GRACE_WITH_CHANNEL_MS = 250L;
    private static final long YT_LEAVE_GRACE_MS = 600L;
    private static final long USAGE_CACHE_TTL_MS = 15000L;

    // Safe Instagram screens where Reels blocking MUST NEVER fire
    private static final String[] IG_SAFE_SCREEN_IDS = new String[]{
            "direct_inbox_recycler_view",
            "inbox_refreshable_thread_list_recyclerview",
            "row_inbox_container",
            "direct_thread_header",
            "direct_thread_title",
            "message_list",
            "row_thread_composer_edittext",
            "direct_text_message_text_view",
            "direct_inbox_search_row",
            "thread_fragment_container",
            "direct_camera_button",
            "direct_expiring_media_viewer",
            "newsfeed_recycler_view",
            "profile_header_container",
            "action_bar_search_edit_text",
            "reel_viewer_root"
    };

    private static final String[] IG_REELS_CONTAINER_IDS = new String[]{
            "clips_viewer_view_pager",
            "clips_video_container",
            "clips_swipe_refresh_container"
    };

    private static final String[] IG_REELS_CONTROL_IDS = new String[]{
            "clips_ufi_component",
            "clips_author_info_component"
    };

    private PrefsManager prefs;
    private ShieldOverlayManager overlayManager;
    private final YouTubeChannelInspector ytInspector = new YouTubeChannelInspector();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private long lastBlockActionTime = 0L;
    private long lastIgReelsBackTime = 0L;
    private long lastToastTime = 0L;
    private long lastYtEvalTime = 0L;

    // YouTube monitoring & Auto-Focus state
    private String activeYtPackage = "";
    private String lastEvaluatedTitleKey = "";
    private boolean lastEvaluatedHadChannel = false;
    private boolean lastEvaluatedWasEdu = false;

    private String nonEduGraceTitleKey = "";
    private long nonEduGraceFirstSeenAt = 0L;

    private boolean autoFocusRequested = false;
    private boolean continueCleanupActive = false;
    private boolean ytHeartbeatScheduled = false;

    // Fallback wall-clock ticker ONLY if OEM ROM blocks background startForegroundService
    private boolean fallbackLocalTickerActive = false;
    private long fallbackLastElapsedMs = 0L;

    private Map<String, Long> cachedUsageMap;
    private long usageCacheUpdatedAt = 0L;

    private final Runnable ytHeartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            ytHeartbeatScheduled = false;
            if (prefs == null || activeYtPackage.isEmpty()) {
                return;
            }
            if (!prefs.isShieldEnforcedNow()) {
                onShieldDisabled();
                return;
            }
            if (!isScreenInteractive()) {
                stopBackgroundAutoFocusCompletely();
                return;
            }
            if (!continueCleanupActive && isYouTubeClassifierEnabled() && !overlayManager.isShowing()) {
                evaluateYouTubeCurrentVideo(activeYtPackage);
            }
            scheduleYtHeartbeat();
        }
    };

    private final Runnable stopAutoFocusGraceRunnable = this::stopBackgroundAutoFocusCompletely;

    private final Runnable fallbackAutoTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!fallbackLocalTickerActive || !autoFocusRequested) return;
            if (!isScreenInteractive() || prefs == null || !prefs.isShieldEnforcedNow()) {
                stopBackgroundAutoFocusCompletely();
                return;
            }
            flushFallbackWallClockDelta();
            mainHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        prefs = new PrefsManager(this);
        overlayManager = new ShieldOverlayManager(this);
    }

    private boolean isYouTubeClassifierEnabled() {
        return prefs != null && (prefs.isAutoFocusOnEduYt() || prefs.isBlockNonEduYt());
    }

    private boolean isScreenInteractive() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (prefs == null) prefs = new PrefsManager(this);
        if (overlayManager == null) overlayManager = new ShieldOverlayManager(this);

        // STRICT GATING: Everything (including YouTube long-form detection) runs ONLY when
        // Always Active Shield is ON, OR when Focus Mode is currently ON!
        if (!prefs.isShieldEnforcedNow()) {
            onShieldDisabled();
            return;
        }

        CharSequence pkgSeq = event.getPackageName();
        if (pkgSeq == null) return;
        String pkg = pkgSeq.toString();

        // Ignore transient system UI (volume bar, notification shade) without killing YouTube tracking
        if (pkg.equals("com.android.systemui") || pkg.equals("com.android.settings")) {
            return;
        }

        // User opened ZenFlip directly -> stop YouTube auto-focus immediately & cleanly
        if (pkg.equals(getPackageName())) {
            onLeftYouTube(true);
            return;
        }

        if (overlayManager.isShowing() || continueCleanupActive) {
            return;
        }

        // 1. Full App Blocker
        Set<String> blockedApps = prefs.getBlockedApps();
        if (blockedApps.contains(pkg)) {
            onLeftYouTube(true);
            if (canTriggerBlock()) {
                lastBlockActionTime = System.currentTimeMillis();
                showAppBlockShield(getAppName(pkg), "App paused by ZenFlip Shield.");
            }
            return;
        }

        // 2. Per-App Daily Usage Limit Check
        int limitMinutes = prefs.getAppDailyLimitMinutes(pkg);
        if (limitMinutes > 0 && UsageStatsHelper.hasUsageStatsPermission(this)) {
            long usedMs = getCachedTodayUsageMs(pkg);
            long limitMs = limitMinutes * 60_000L;
            if (usedMs >= limitMs) {
                onLeftYouTube(true);
                if (canTriggerBlock()) {
                    lastBlockActionTime = System.currentTimeMillis();
                    String usedStr = UsageStatsHelper.formatDurationShort(usedMs);
                    showAppBlockShield(
                            getAppName(pkg) + " Limit Reached",
                            "Daily limit of " + limitMinutes + "m reached (" + usedStr + " used today)."
                    );
                }
                return;
            }
        }

        // 3. YouTube: Shorts Blocker + Instant Offline & Online Educational Detector
        if (SocialAppDetector.YOUTUBE_PACKAGES.contains(pkg)) {
            activeYtPackage = pkg;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                try {
                    if (prefs.isBlockShorts() && isYouTubeShortsOpen(root, pkg)) {
                        stopBackgroundAutoFocusCompletely();
                        resetYtTrackingOnly();
                        if (canTriggerBlock()) {
                            lastBlockActionTime = System.currentTimeMillis();
                            overlayManager.haltMediaPlayback();
                            performGlobalAction(GLOBAL_ACTION_BACK);
                            mainHandler.postDelayed(() -> overlayManager.releaseAudioFocus(), 450L);
                            showSubtleToast("Shorts blocked  •  Stay focused");
                        }
                        return;
                    }
                } finally {
                    root.recycle();
                }
            }

            if (isYouTubeClassifierEnabled()) {
                scheduleYtHeartbeat();
                long now = System.currentTimeMillis();
                if ((now - lastYtEvalTime) >= YT_EVENT_THROTTLE_MS) {
                    evaluateYouTubeCurrentVideo(pkg);
                }
            } else {
                onLeftYouTube(true);
            }
            return;
        } else {
            // User switched away from YouTube (Home launcher or another app) -> turn Auto-Focus completely OFF
            onLeftYouTube(false);
        }

        // 4. Strict Instagram Reels-Only Blocker (DMs, chats, notifications, feed & profile remain open)
        if (SocialAppDetector.INSTAGRAM_PACKAGES.contains(pkg) && prefs.isBlockReels()) {
            long now = System.currentTimeMillis();
            if ((now - lastIgReelsBackTime) < IG_REELS_DEBOUNCE_MS) {
                return;
            }

            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            try {
                if (isInstagramReelsActivelyOpen(root, pkg)) {
                    lastIgReelsBackTime = now;
                    lastBlockActionTime = now;
                    overlayManager.haltMediaPlayback();
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    mainHandler.postDelayed(() -> overlayManager.releaseAudioFocus(), 450L);
                    showSubtleToast("Reels blocked  •  DMs & feed stay open");
                }
            } finally {
                root.recycle();
            }
        }
    }

    /**
     * Instant (<350ms) YouTube long-form evaluation working on BOTH online & offline downloaded videos.
     * - EDU video -> starts background Auto-Focus IMMEDIATELY (0ms settle delay!)
     * - Video switch -> rechecks immediately on title change
     * - NON-EDU video -> immediately turns Auto-Focus OFF & shows detailed shield with CONTINUE -> fresh YouTube Home
     */
    private void evaluateYouTubeCurrentVideo(String ytPkg) {
        lastYtEvalTime = System.currentTimeMillis();
        if (!prefs.isShieldEnforcedNow()) {
            onShieldDisabled();
            return;
        }

        YouTubeChannelInspector.InspectionResult res = ytInspector.inspect(this, ytPkg);

        if (!res.isWatchPage) {
            resetYtTrackingOnly();
            if (autoFocusRequested) {
                scheduleStopAutoFocusGrace();
            }
            return;
        }

        cancelStopAutoFocusGrace();

        String title = res.detectedTitle == null ? "" : res.detectedTitle.trim();
        String channel = res.detectedChannel == null ? "" : res.detectedChannel.trim();

        // Fullscreen continuation: keep verified session running smoothly while controls/title are hidden
        if (res.isFullscreen && title.isEmpty() && channel.isEmpty()) {
            if (ytInspector.hasCachedSession() && ytInspector.isCachedSessionEdu()) {
                if (prefs.isAutoFocusOnEduYt() && !autoFocusRequested) {
                    startBackgroundAutoFocus(
                            ytInspector.getCachedTitle(),
                            ytInspector.getCachedChannel(),
                            ytInspector.getCachedConfidence(),
                            res.isOfflineDownloadView
                    );
                }
            }
            return;
        }

        if (title.isEmpty() && channel.isEmpty()) {
            return;
        }

        String titleKey = YouTubeChannelInspector.normalize(title);
        if (titleKey.isEmpty()) {
            titleKey = YouTubeChannelInspector.normalize(channel);
        }
        if (titleKey.isEmpty()) return;

        boolean hasChannelNow = !channel.isEmpty();

        // Already classified this exact video?
        if (titleKey.equals(lastEvaluatedTitleKey)) {
            if (lastEvaluatedWasEdu) {
                if (prefs.isAutoFocusOnEduYt() && !autoFocusRequested) {
                    startBackgroundAutoFocus(title, channel, ytInspector.getCachedConfidence(), res.isOfflineDownloadView);
                }
                return;
            }
            // If previously evaluated as NON-EDU without a channel name and channel JUST appeared, re-check once!
            if (!lastEvaluatedHadChannel && hasChannelNow) {
                // Fall through to re-evaluate with newly rendered channel
            } else if (!prefs.isBlockNonEduYt()) {
                return;
            }
        }

        // Run 100% offline classifier (<1ms, zero network calls!)
        OfflineEduClassifier.Result verdict = OfflineEduClassifier.classify(
                title,
                channel,
                res.metadataContext,
                prefs.getStudyChannels(),
                res.topCandidates
        );

        String modeTag = res.isOfflineDownloadView ? "OFFLINE" : "ONLINE";
        String debugLine = "[" + (verdict.isEducational ? "EDU " : "NON-EDU ") + verdict.confidencePercent + "% • " + modeTag + "] "
                + verdict.reason
                + " | Title: " + (title.isEmpty() ? "?" : title)
                + (channel.isEmpty() ? "" : " | Ch: " + channel);
        prefs.setDebugLastRead(debugLine);

        if (verdict.isEducational) {
            // INSTANT 0ms EDU acceptance & automatic background Focus Mode start!
            lastEvaluatedTitleKey = titleKey;
            lastEvaluatedHadChannel = hasChannelNow;
            lastEvaluatedWasEdu = true;
            nonEduGraceTitleKey = "";
            nonEduGraceFirstSeenAt = 0L;

            ytInspector.cacheVideoVerdict(title, channel, true, verdict.confidencePercent, verdict.reason);

            if (prefs.isAutoFocusOnEduYt()) {
                boolean wasAlreadyActive = autoFocusRequested;
                startBackgroundAutoFocus(title, channel, verdict.confidencePercent, res.isOfflineDownloadView);
                if (!wasAlreadyActive || prefs.isDebugToast()) {
                    showSubtleToast("Auto-Focus ON • EDU (" + verdict.confidencePercent + "%)");
                }
            } else if (prefs.isDebugToast()) {
                showSubtleToast("EDU (" + verdict.confidencePercent + "%) • " + verdict.reason);
            }
            return;
        }

        // NON-EDU video detected -> immediately turn off background Auto-Focus so non-study time is NOT counted
        if (autoFocusRequested) {
            stopBackgroundAutoFocusCompletely();
        }

        if (!prefs.isBlockNonEduYt()) {
            lastEvaluatedTitleKey = titleKey;
            lastEvaluatedHadChannel = hasChannelNow;
            lastEvaluatedWasEdu = false;
            ytInspector.cacheVideoVerdict(title, channel, false, verdict.confidencePercent, verdict.reason);
            showSubtleToast("Auto-Focus OFF • Non-study video (" + verdict.confidencePercent + "%)");
            return;
        }

        // Short grace window (250ms if channel visible, 900ms if waiting for channel node to render)
        long now = System.currentTimeMillis();
        if (!titleKey.equals(nonEduGraceTitleKey)) {
            nonEduGraceTitleKey = titleKey;
            nonEduGraceFirstSeenAt = now;
            return;
        }
        long requiredGrace = hasChannelNow ? YT_NON_EDU_GRACE_WITH_CHANNEL_MS : YT_NON_EDU_GRACE_NO_CHANNEL_MS;
        if ((now - nonEduGraceFirstSeenAt) < requiredGrace) {
            return;
        }

        if (canTriggerBlock()) {
            lastBlockActionTime = now;
            lastEvaluatedTitleKey = "";
            nonEduGraceTitleKey = "";
            nonEduGraceFirstSeenAt = 0L;
            ytInspector.resetSessionCache();

            StringBuilder reasonMsg = new StringBuilder();
            reasonMsg.append("YouTube Focus Shield paused this video because it was detected as non-educational (")
                    .append(verdict.confidencePercent).append("% confidence).");
            if (!title.isEmpty()) {
                reasonMsg.append("\n\nVideo: \"").append(title).append("\"");
            }
            if (!channel.isEmpty()) {
                reasonMsg.append("\nChannel: ").append(channel);
            } else if (res.isOfflineDownloadView) {
                reasonMsg.append("\nSource: Offline Downloaded Video");
            }
            reasonMsg.append("\nWhy: ").append(verdict.reason);
            reasonMsg.append("\n\nTap Continue to close this video and open a fresh YouTube Home page.");

            final String targetYtPkg = ytPkg;
            final boolean wasFullscreen = res.isFullscreen;

            overlayManager.showShield(
                    "Non-Study Video Detected",
                    reasonMsg.toString(),
                    "CONTINUE",
                    () -> closeVideoAndOpenFreshYouTubeHome(targetYtPkg, wasFullscreen)
            );
        }
    }

    /**
     * Completely closes the playing/paused YouTube video (destroying both internal floating miniplayer
     * and preventing external PiP) and lands the user cleanly on a fresh YouTube Home page.
     * The pure #000000 overlay stays on top during cleanup so the user sees zero flicker.
     */
    private void closeVideoAndOpenFreshYouTubeHome(String ytPkg, boolean wasFullscreen) {
        continueCleanupActive = true;
        lastBlockActionTime = System.currentTimeMillis() + 1800L;
        resetYtTrackingOnly();

        // Keep video strictly paused so PiP can NEVER spawn
        overlayManager.haltMediaPlayback();

        // Step 1: Collapse watch page (exit fullscreen first if needed, then minimize to miniplayer)
        performGlobalAction(GLOBAL_ACTION_BACK);
        if (wasFullscreen) {
            mainHandler.postDelayed(() -> performGlobalAction(GLOBAL_ACTION_BACK), 150L);
        }

        long closeMiniDelay = wasFullscreen ? 340L : 220L;

        // Step 2: Click YouTube's internal miniplayer Close ('X') button to destroy the video completely
        mainHandler.postDelayed(() -> {
            overlayManager.haltMediaPlayback();
            ytInspector.clickMiniplayerCloseButton(this, ytPkg);
        }, closeMiniDelay);

        // Step 3: Tap YouTube's Home tab & run a second miniplayer-close sweep
        mainHandler.postDelayed(() -> {
            ytInspector.clickMiniplayerCloseButton(this, ytPkg);
            ytInspector.clickYouTubeHomeTab(this, ytPkg);
        }, closeMiniDelay + 180L);

        // Step 4: Ensure YouTube is open on a fresh Home screen (in case BACK exited YouTube)
        mainHandler.postDelayed(() -> {
            boolean stillInYt = isPackageInActiveWindow(ytPkg);
            if (!stillInYt) {
                try {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(ytPkg);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(launch);
                    }
                } catch (Exception ignored) {
                }
            } else {
                ytInspector.clickMiniplayerCloseButton(this, ytPkg);
                ytInspector.clickYouTubeHomeTab(this, ytPkg);
            }
        }, closeMiniDelay + 340L);

        // Step 5: Final close-miniplayer check, then dismiss overlay cleanly!
        mainHandler.postDelayed(() -> {
            ytInspector.clickMiniplayerCloseButton(this, ytPkg);
            continueCleanupActive = false;
            lastBlockActionTime = System.currentTimeMillis();
            overlayManager.dismiss();
        }, closeMiniDelay + 500L);
    }

    private boolean isPackageInActiveWindow(String pkg) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence p = root.getPackageName();
            return p != null && pkg.equals(p.toString());
        } finally {
            root.recycle();
        }
    }

    private void showAppBlockShield(String title, String message) {
        overlayManager.showShield(title, message, "RETURN TO FOCUS", () -> {
            performGlobalAction(GLOBAL_ACTION_HOME);
            mainHandler.postDelayed(() -> {
                overlayManager.dismiss();
                Intent main = new Intent(this, MainActivity.class);
                main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(main);
            }, 150L);
        });
    }

    private void startBackgroundAutoFocus(String title, String channel, int confidence, boolean offlineVideo) {
        cancelStopAutoFocusGrace();
        autoFocusRequested = true;
        String sub = (offlineVideo ? "Offline " : "") + "EDU " + confidence + "%"
                + (channel != null && !channel.isEmpty() ? " • " + channel : "");

        try {
            Intent svc = new Intent(this, FocusTimerService.class);
            svc.setAction(FocusTimerService.ACTION_START_AUTO_YT);
            svc.putExtra("video_title", title != null ? title : "");
            svc.putExtra("video_subtitle", sub);
            ContextCompat.startForegroundService(this, svc);
            stopFallbackTicker();
        } catch (Exception e) {
            prefs.setAutoFocusActive(true);
            prefs.setSessionRunning(true);
            prefs.setAutoFocusVideoTitle(title != null ? title : "Educational Video");
            startFallbackTicker();
        }
    }

    private void stopBackgroundAutoFocusCompletely() {
        cancelStopAutoFocusGrace();
        if (fallbackLocalTickerActive) {
            flushFallbackWallClockDelta();
            stopFallbackTicker();
            if (!prefs.isManualSessionRunning()) {
                prefs.setSessionRunning(false);
            }
            CloudSyncManager.getInstance(this).syncNow(prefs.isSessionRunning(), false);
        }
        if (!autoFocusRequested && !prefs.isAutoFocusActive()) {
            return;
        }
        autoFocusRequested = false;
        prefs.setAutoFocusActive(false);
        prefs.setAutoFocusVideoTitle("");
        try {
            Intent svc = new Intent(this, FocusTimerService.class);
            svc.setAction(FocusTimerService.ACTION_STOP_AUTO_YT);
            startService(svc);
        } catch (Exception ignored) {
        }
    }

    private void startFallbackTicker() {
        if (fallbackLocalTickerActive) return;
        fallbackLocalTickerActive = true;
        fallbackLastElapsedMs = SystemClock.elapsedRealtime();
        mainHandler.removeCallbacks(fallbackAutoTickRunnable);
        mainHandler.postDelayed(fallbackAutoTickRunnable, 1000L);
    }

    private void flushFallbackWallClockDelta() {
        long nowMs = SystemClock.elapsedRealtime();
        if (fallbackLastElapsedMs <= 0L) {
            fallbackLastElapsedMs = nowMs;
            return;
        }
        long elapsedSec = (nowMs - fallbackLastElapsedMs) / 1000L;
        if (elapsedSec > 0L) {
            elapsedSec = Math.min(elapsedSec, 300L);
            fallbackLastElapsedMs += elapsedSec * 1000L;
            if (prefs != null) {
                prefs.incrementTodayStudySeconds(elapsedSec);
                prefs.incrementAutoYtTodaySeconds(elapsedSec);
                if (prefs.getUnsyncedDeltaSeconds() >= 60L) {
                    CloudSyncManager.getInstance(this).syncNow(true, false);
                }
            }
        }
    }

    private void stopFallbackTicker() {
        fallbackLocalTickerActive = false;
        fallbackLastElapsedMs = 0L;
        mainHandler.removeCallbacks(fallbackAutoTickRunnable);
    }

    private void onShieldDisabled() {
        if (!activeYtPackage.isEmpty() || autoFocusRequested || ytHeartbeatScheduled) {
            activeYtPackage = "";
            cancelYtHeartbeat();
            resetYtTrackingOnly();
            stopBackgroundAutoFocusCompletely();
        }
    }

    private void onLeftYouTube(boolean immediateStop) {
        if (!activeYtPackage.isEmpty() || autoFocusRequested) {
            activeYtPackage = "";
            cancelYtHeartbeat();
            resetYtTrackingOnly();
            if (autoFocusRequested || prefs.isAutoFocusActive()) {
                if (immediateStop) {
                    stopBackgroundAutoFocusCompletely();
                } else {
                    scheduleStopAutoFocusGrace();
                }
            }
        }
    }

    private void resetYtTrackingOnly() {
        lastEvaluatedTitleKey = "";
        lastEvaluatedHadChannel = false;
        lastEvaluatedWasEdu = false;
        nonEduGraceTitleKey = "";
        nonEduGraceFirstSeenAt = 0L;
        ytInspector.resetSessionCache();
    }

    private void scheduleYtHeartbeat() {
        if (ytHeartbeatScheduled) return;
        ytHeartbeatScheduled = true;
        mainHandler.postDelayed(ytHeartbeatRunnable, YT_HEARTBEAT_MS);
    }

    private void cancelYtHeartbeat() {
        ytHeartbeatScheduled = false;
        mainHandler.removeCallbacks(ytHeartbeatRunnable);
    }

    private void scheduleStopAutoFocusGrace() {
        mainHandler.removeCallbacks(stopAutoFocusGraceRunnable);
        mainHandler.postDelayed(stopAutoFocusGraceRunnable, YT_LEAVE_GRACE_MS);
    }

    private void cancelStopAutoFocusGrace() {
        mainHandler.removeCallbacks(stopAutoFocusGraceRunnable);
    }

    private boolean isInstagramReelsActivelyOpen(AccessibilityNodeInfo root, String igPkg) {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;

        for (String safeId : IG_SAFE_SCREEN_IDS) {
            List<AccessibilityNodeInfo> safeNodes = root.findAccessibilityNodeInfosByViewId(igPkg + ":id/" + safeId);
            if (safeNodes != null && !safeNodes.isEmpty()) {
                boolean visibleOnScreen = hasVisibleInViewport(safeNodes, screenW, screenH, 20, 20);
                recycleAll(safeNodes);
                if (visibleOnScreen) return false;
            }
        }

        if (hasFocusedEditableNode(root, 0)) {
            return false;
        }

        int minReelsW = (int) (screenW * 0.65f);
        int minReelsH = (int) (screenH * 0.45f);
        for (String containerId : IG_REELS_CONTAINER_IDS) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(igPkg + ":id/" + containerId);
            if (nodes != null && !nodes.isEmpty()) {
                boolean activeOnScreen = hasVisibleInViewport(nodes, screenW, screenH, minReelsW, minReelsH);
                recycleAll(nodes);
                if (activeOnScreen) return true;
            }
        }

        boolean ufiVisible = false;
        boolean authorVisible = false;
        List<AccessibilityNodeInfo> ufiNodes = root.findAccessibilityNodeInfosByViewId(igPkg + ":id/" + IG_REELS_CONTROL_IDS[0]);
        if (ufiNodes != null && !ufiNodes.isEmpty()) {
            ufiVisible = hasVisibleInViewport(ufiNodes, screenW, screenH, 16, 16);
            recycleAll(ufiNodes);
        }
        if (ufiVisible) {
            List<AccessibilityNodeInfo> authorNodes = root.findAccessibilityNodeInfosByViewId(igPkg + ":id/" + IG_REELS_CONTROL_IDS[1]);
            if (authorNodes != null && !authorNodes.isEmpty()) {
                authorVisible = hasVisibleInViewport(authorNodes, screenW, screenH, 16, 16);
                recycleAll(authorNodes);
            }
        }
        if (ufiVisible && authorVisible) return true;

        return isReelsTabSelectedInTree(root, screenW, screenH, 0);
    }

    private boolean hasVisibleInViewport(List<AccessibilityNodeInfo> nodes, int screenW, int screenH,
                                         int minWidth, int minHeight) {
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (n == null || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            boolean intersectsScreen = r.right > 0 && r.left < screenW && r.bottom > 0 && r.top < screenH;
            if (!intersectsScreen) continue;
            int visW = Math.min(r.right, screenW) - Math.max(r.left, 0);
            int visH = Math.min(r.bottom, screenH) - Math.max(r.top, 0);
            if (visW >= minWidth && visH >= minHeight) return true;
        }
        return false;
    }

    private boolean hasFocusedEditableNode(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 12) return false;
        if (node.isEditable() && node.isFocused() && node.isVisibleToUser()) return true;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = hasFocusedEditableNode(child, depth + 1);
                child.recycle();
                if (found) return true;
            }
        }
        return false;
    }

    private boolean isReelsTabSelectedInTree(AccessibilityNodeInfo node, int screenW, int screenH, int depth) {
        if (node == null || depth > 14) return false;
        if (node.isVisibleToUser() && node.isSelected()) {
            CharSequence desc = node.getContentDescription();
            if (desc != null && desc.toString().trim().equalsIgnoreCase("Reels")) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (r.top >= screenH * 0.78f && r.left >= 0 && r.right <= screenW + 20) return true;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = isReelsTabSelectedInTree(child, screenW, screenH, depth + 1);
                child.recycle();
                if (found) return true;
            }
        }
        return false;
    }

    private long getCachedTodayUsageMs(String pkg) {
        long now = System.currentTimeMillis();
        if (cachedUsageMap == null || (now - usageCacheUpdatedAt) > USAGE_CACHE_TTL_MS) {
            cachedUsageMap = UsageStatsHelper.getTodayUsageMillisMap(this);
            usageCacheUpdatedAt = now;
        }
        Long val = cachedUsageMap.get(pkg);
        return val == null ? 0L : val;
    }

    private boolean isYouTubeShortsOpen(AccessibilityNodeInfo root, String ytPkg) {
        String[] shortViewIds = new String[]{
                "reel_recycler",
                "reel_player_page_container",
                "reel_watch_player",
                "reel_progress_bar",
                "reel_main_title",
                "shorts_player",
                "reel_dyn_remix"
        };
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        for (String id : shortViewIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(ytPkg + ":id/" + id);
            if (nodes != null && !nodes.isEmpty()) {
                boolean vis = hasVisibleInViewport(nodes, screenW, screenH, 20, 20);
                recycleAll(nodes);
                if (vis) return true;
            }
        }
        return scanTreeForShortsFallback(root, 0);
    }

    private boolean scanTreeForShortsFallback(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 14) return false;
        if (node.isVisibleToUser()) {
            String resId = node.getViewIdResourceName();
            if (resId != null) {
                String lower = resId.toLowerCase(Locale.US);
                if (lower.contains("reel_player") || lower.contains("shorts_player") || lower.contains("reel_recycler")) {
                    return true;
                }
            }
            CharSequence desc = node.getContentDescription();
            if (desc != null) {
                String d = desc.toString().trim();
                if ((d.equalsIgnoreCase("Shorts") && node.isSelected())
                        || d.equalsIgnoreCase("Remix this Short")
                        || d.equalsIgnoreCase("Pause Short")) {
                    return true;
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = scanTreeForShortsFallback(child, depth + 1);
                child.recycle();
                if (found) return true;
            }
        }
        return false;
    }

    private boolean canTriggerBlock() {
        return (System.currentTimeMillis() - lastBlockActionTime) > ACTION_COOLDOWN_MS;
    }

    private void showSubtleToast(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastToastTime < 1800L) return;
        lastToastTime = now;
        mainHandler.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show());
    }

    private String getAppName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    private void recycleAll(List<AccessibilityNodeInfo> list) {
        if (list == null) return;
        for (AccessibilityNodeInfo node : list) {
            if (node != null) {
                try {
                    node.recycle();
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public void onInterrupt() {
        cancelYtHeartbeat();
        stopBackgroundAutoFocusCompletely();
    }

    @Override
    public void onDestroy() {
        cancelYtHeartbeat();
        stopBackgroundAutoFocusCompletely();
        if (overlayManager != null) overlayManager.dismiss();
        super.onDestroy();
    }
}
