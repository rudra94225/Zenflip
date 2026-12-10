package com.zenflip.focus;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Rect;
import android.media.AudioManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Instant Multi-Signal YouTube Accessibility Inspector (Works on BOTH Online & Offline Downloads):
 * - Reliably detects open watch pages even when player controls auto-hide or offline mode disables Like/Subscribe
 * - Excludes Search, Shorts, Miniplayer, Settings, and Downloads/History browse lists via toolbar detection
 * - Extracts Title + Channel strictly from the current-video metadata band right below the player
 * - Provides direct Accessibility actions to close YouTube's internal floating miniplayer & tap Home tab
 */
public class YouTubeChannelInspector {

    public static class InspectionResult {
        public boolean isWatchPage;
        public boolean isFullscreen;
        public boolean isOfflineDownloadView;
        public String detectedTitle = "";
        public String detectedChannel = "";
        public String metadataContext = "";
        public List<String> topCandidates = new ArrayList<>();
    }

    private static final Pattern NON_ALNUM_PATTERN = Pattern.compile("[^a-z0-9\\s]");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");

    private static final Pattern PLAYER_CONTROL_NOISE = Pattern.compile(
            "(?i)(video player|minutes?\\s+\\d+\\s+seconds?\\s+of|seconds?\\s+of|seek slider|rewind|fast forward|play video|pause video|previous video|next video|enter fullscreen|exit fullscreen|captions|autoplay|cast\\.|like this video|dislike this video|share|remix|download|downloaded|delete from downloads|remove from downloads|save to playlist|comments?\\s*\\d*|add a comment|hide controls|more options|minimize|playback speed|you are offline|you're offline|no internet|no connection|go to downloads)"
    );

    private static final Pattern UI_ACTION_NOISE = Pattern.compile(
            "(?i)^(subscribe|subscribed|join|share|download|downloaded|delete|remove|clip|save|remix|thanks|live chat|comments|more|show more|collapse|minimize|close|chapters|transcript|all|related|for you|from .*|recently uploaded|watched|up next|downloads|offline|library|home|shorts|subscriptions|you|new to you|play|pause|skip|ad|sponsored|visit advertiser|available offline|smart downloads)$"
    );

    private static final String[] CHANNEL_IDS = new String[]{
            "channel_name",
            "owner_text",
            "owner",
            "author",
            "slim_owner",
            "channel_navigation_container"
    };

    private static final String[] TITLE_IDS = new String[]{
            "title",
            "video_title",
            "watch_title",
            "player_video_title_view"
    };

    private static final String[] WATCH_PLAYER_IDS = new String[]{
            "watch_player",
            "player_view",
            "next_gen_watch_layout",
            "watch_while_time_bar_view",
            "player_fragment_container",
            "player_overlays",
            "watch_panel",
            "watch_list",
            "offline_watch_layout",
            "slim_video_information_renderer",
            "watch_metadata_cards"
    };

    private static final String[] MINIPLAYER_CLOSE_IDS = new String[]{
            "modern_miniplayer_close",
            "miniplayer_close_button",
            "floaty_bar_close_button",
            "close_button",
            "dismiss_button",
            "player_dismiss_button"
    };

    private boolean cachedSessionActive = false;
    private boolean cachedSessionIsEdu = false;
    private String cachedTitle = "";
    private String cachedChannel = "";
    private String cachedReason = "";
    private int cachedConfidence = 0;

    public void resetSessionCache() {
        cachedSessionActive = false;
        cachedSessionIsEdu = false;
        cachedTitle = "";
        cachedChannel = "";
        cachedReason = "";
        cachedConfidence = 0;
    }

    public void cacheVideoVerdict(String title, String channel, boolean isEdu, int confidence, String reason) {
        cachedSessionActive = true;
        cachedSessionIsEdu = isEdu;
        if (title != null && !title.trim().isEmpty()) cachedTitle = title.trim();
        if (channel != null && !channel.trim().isEmpty()) cachedChannel = channel.trim();
        cachedConfidence = confidence;
        cachedReason = reason == null ? "" : reason;
    }

    public boolean hasCachedSession() {
        return cachedSessionActive;
    }

    public boolean isCachedSessionEdu() {
        return cachedSessionIsEdu;
    }

    public String getCachedTitle() {
        return cachedTitle;
    }

    public String getCachedChannel() {
        return cachedChannel;
    }

    public String getCachedReason() {
        return cachedReason;
    }

    public int getCachedConfidence() {
        return cachedConfidence;
    }

    public InspectionResult inspect(AccessibilityService service, String ytPackage) {
        InspectionResult result = new InspectionResult();

        List<AccessibilityNodeInfo> roots = collectYouTubeRoots(service, ytPackage);
        if (roots.isEmpty()) {
            resetSessionCache();
            return result;
        }

        try {
            int screenW = service.getResources().getDisplayMetrics().widthPixels;
            int screenH = service.getResources().getDisplayMetrics().heightPixels;

            // 1. Exclude active Search input
            for (AccessibilityNodeInfo root : roots) {
                List<AccessibilityNodeInfo> searchNodes = root.findAccessibilityNodeInfosByViewId(ytPackage + ":id/search_edit_text");
                if (searchNodes != null && !searchNodes.isEmpty()) {
                    boolean visible = hasAnyVisible(searchNodes);
                    recycleAll(searchNodes);
                    if (visible) {
                        resetSessionCache();
                        return result;
                    }
                }
            }

            // 2. Detect Watch Player by View IDs & Miniplayer check
            Rect playerRect = new Rect();
            boolean foundPlayerById = false;
            boolean isMiniPlayer = false;

            for (AccessibilityNodeInfo root : roots) {
                List<AccessibilityNodeInfo> mini = root.findAccessibilityNodeInfosByViewId(ytPackage + ":id/floaty_bar_controls_container");
                if (mini != null && !mini.isEmpty()) {
                    if (hasAnyVisible(mini)) isMiniPlayer = true;
                    recycleAll(mini);
                }

                for (String pid : WATCH_PLAYER_IDS) {
                    List<AccessibilityNodeInfo> pNodes = root.findAccessibilityNodeInfosByViewId(ytPackage + ":id/" + pid);
                    if (pNodes != null && !pNodes.isEmpty()) {
                        for (AccessibilityNodeInfo pn : pNodes) {
                            if (pn.isVisibleToUser()) {
                                Rect r = new Rect();
                                pn.getBoundsInScreen(r);
                                if (r.width() >= screenW * 0.50f && r.height() >= 80) {
                                    foundPlayerById = true;
                                    if (r.top < screenH * 0.35f && r.height() > playerRect.height()
                                            && (pid.contains("player") || pid.contains("overlay"))) {
                                        playerRect.set(r);
                                    }
                                }
                            }
                        }
                        recycleAll(pNodes);
                    }
                }
            }

            // 3. Structural scan for online + offline watch markers, browse toolbars, bottom nav & miniplayer
            StructuralScan scan = new StructuralScan();
            for (AccessibilityNodeInfo root : roots) {
                int[] budget = new int[]{0};
                scanStructure(root, screenW, screenH, scan, 0, budget);
            }

            if (isMiniPlayer || scan.hasMiniPlayerLabel) {
                resetSessionCache();
                return result;
            }

            if (playerRect.height() < screenH * 0.14f && scan.detectedPlayerRect.height() >= screenH * 0.14f) {
                playerRect.set(scan.detectedPlayerRect);
            }

            AudioManager am = (AudioManager) service.getSystemService(Context.AUDIO_SERVICE);
            boolean isAudioPlaying = am != null && am.isMusicActive();

            // A browse list (Downloads list, History, Settings, Library) shows a top toolbar with "Navigate up"
            // or a main bottom navigation bar without an active video player.
            boolean onBrowseListScreen = scan.hasTopBrowseToolbar || (scan.hasMainBottomNavBar && !foundPlayerById && !scan.hasPlayerAccessibilityMarker);

            boolean confirmedWatchPage = !onBrowseListScreen && (
                    foundPlayerById
                            || scan.hasPlayerAccessibilityMarker
                            || (!scan.hasMainBottomNavBar && scan.watchActionCount >= 1)
                            || (!scan.hasMainBottomNavBar && scan.hasDownloadedMarker)
                            || (!scan.hasMainBottomNavBar && isAudioPlaying)
            );

            if (!confirmedWatchPage) {
                resetSessionCache();
                return result;
            }

            result.isWatchPage = true;
            result.isOfflineDownloadView = scan.hasDownloadedMarker;

            int effectivePlayerBottom = playerRect.bottom > 0
                    ? playerRect.bottom
                    : (int) (Math.min(screenW, screenH) * 0.5625f + screenH * 0.04f);

            result.isFullscreen = (playerRect.height() >= screenH * 0.72f)
                    || (playerRect.width() >= screenW * 0.90f && playerRect.height() >= screenH * 0.68f)
                    || scan.hasExitFullscreenMarker;

            // 4. Extract current video Title, Channel, and Metadata ONLY from header band below player
            int metadataZoneTop = Math.max(0, effectivePlayerBottom - 60);
            int metadataZoneBottom = result.isFullscreen
                    ? screenH
                    : Math.min(screenH, effectivePlayerBottom + (int) (screenH * 0.42f));

            Set<String> directTitles = new LinkedHashSet<>();
            Set<String> directChannels = new LinkedHashSet<>();
            Set<String> headerBandTexts = new LinkedHashSet<>();

            for (AccessibilityNodeInfo root : roots) {
                for (String tid : TITLE_IDS) {
                    List<AccessibilityNodeInfo> tNodes = root.findAccessibilityNodeInfosByViewId(ytPackage + ":id/" + tid);
                    if (tNodes != null) {
                        for (AccessibilityNodeInfo tn : tNodes) {
                            if (tn.isVisibleToUser()) {
                                Rect b = new Rect();
                                tn.getBoundsInScreen(b);
                                if (result.isFullscreen || b.top <= metadataZoneBottom) {
                                    extractNodeStrings(tn, directTitles);
                                }
                            }
                        }
                        recycleAll(tNodes);
                    }
                }

                for (String cid : CHANNEL_IDS) {
                    List<AccessibilityNodeInfo> cNodes = root.findAccessibilityNodeInfosByViewId(ytPackage + ":id/" + cid);
                    if (cNodes != null) {
                        for (AccessibilityNodeInfo cn : cNodes) {
                            if (cn.isVisibleToUser()) {
                                Rect b = new Rect();
                                cn.getBoundsInScreen(b);
                                if (b.top <= metadataZoneBottom) {
                                    extractNodeStrings(cn, directChannels);
                                }
                            }
                        }
                        recycleAll(cNodes);
                    }
                }

                int[] budget = new int[]{0};
                collectHeaderBandMetadata(root, metadataZoneTop, metadataZoneBottom,
                        result.isFullscreen, directTitles, directChannels, headerBandTexts, 0, budget);
            }

            List<String> allCandidates = new ArrayList<>();
            allCandidates.addAll(directTitles);
            for (String c : directChannels) {
                if (!allCandidates.contains(c)) allCandidates.add(c);
            }
            for (String h : headerBandTexts) {
                if (!allCandidates.contains(h)) allCandidates.add(h);
            }

            String foundTitle = pickBestTitle(directTitles, headerBandTexts, allCandidates);
            String foundChannel = pickBestChannel(directChannels, headerBandTexts, allCandidates, foundTitle);

            result.detectedTitle = foundTitle;
            result.detectedChannel = foundChannel;

            StringBuilder ctx = new StringBuilder();
            int cap = Math.min(8, allCandidates.size());
            for (int i = 0; i < cap; i++) {
                String cand = allCandidates.get(i);
                result.topCandidates.add(cand);
                ctx.append(cand).append(" ");
            }
            result.metadataContext = ctx.toString().trim();

            return result;
        } finally {
            recycleAll(roots);
        }
    }

    /**
     * Finds and clicks YouTube's internal floating miniplayer Close (`X`) button so no video remains loaded.
     */
    public boolean clickMiniplayerCloseButton(AccessibilityService service, String ytPackage) {
        List<AccessibilityNodeInfo> roots = collectYouTubeRoots(service, ytPackage);
        if (roots.isEmpty()) return false;
        int screenH = service.getResources().getDisplayMetrics().heightPixels;

        try {
            // Pass 1: Direct miniplayer close button View IDs
            for (AccessibilityNodeInfo root : roots) {
                for (String cid : MINIPLAYER_CLOSE_IDS) {
                    List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(ytPackage + ":id/" + cid);
                    if (nodes != null) {
                        for (AccessibilityNodeInfo n : nodes) {
                            if (n != null && n.isVisibleToUser()) {
                                Rect r = new Rect();
                                n.getBoundsInScreen(r);
                                // Miniplayer sits in the lower half of the screen
                                if (r.top >= screenH * 0.45f) {
                                    if (clickNodeOrParent(n)) {
                                        recycleAll(nodes);
                                        return true;
                                    }
                                }
                            }
                        }
                        recycleAll(nodes);
                    }
                }
            }

            // Pass 2: Recursive contentDescription scan for "Close miniplayer" / "Close player" / "Dismiss"
            for (AccessibilityNodeInfo root : roots) {
                if (findAndClickByDesc(root, screenH, true, 0, new int[]{0})) {
                    return true;
                }
            }
            return false;
        } finally {
            recycleAll(roots);
        }
    }

    /**
     * Finds and clicks YouTube's bottom navigation "Home" tab to open a fresh Home feed.
     */
    public boolean clickYouTubeHomeTab(AccessibilityService service, String ytPackage) {
        List<AccessibilityNodeInfo> roots = collectYouTubeRoots(service, ytPackage);
        if (roots.isEmpty()) return false;
        int screenH = service.getResources().getDisplayMetrics().heightPixels;

        try {
            for (AccessibilityNodeInfo root : roots) {
                if (findAndClickByDesc(root, screenH, false, 0, new int[]{0})) {
                    return true;
                }
            }
            return false;
        } finally {
            recycleAll(roots);
        }
    }

    private boolean findAndClickByDesc(AccessibilityNodeInfo node,
                                       int screenH,
                                       boolean lookingForCloseMiniplayer,
                                       int depth,
                                       int[] budget) {
        if (node == null || depth > 20 || budget[0] > 700) return false;
        budget[0]++;

        if (node.isVisibleToUser()) {
            CharSequence descSeq = node.getContentDescription();
            CharSequence textSeq = node.getText();
            String desc = descSeq == null ? "" : descSeq.toString().trim().toLowerCase(Locale.US);
            String text = textSeq == null ? "" : textSeq.toString().trim().toLowerCase(Locale.US);

            Rect r = new Rect();
            node.getBoundsInScreen(r);

            if (lookingForCloseMiniplayer) {
                boolean matchesClose = desc.contains("close miniplayer")
                        || desc.contains("dismiss miniplayer")
                        || desc.contains("close player")
                        || desc.equals("close video")
                        || (desc.equals("close") && r.top >= screenH * 0.55f);
                if (matchesClose && clickNodeOrParent(node)) {
                    return true;
                }
            } else {
                // Bottom nav "Home" tab
                boolean matchesHome = (desc.equals("home") || text.equals("home")) && r.top >= screenH * 0.78f;
                if (matchesHome && clickNodeOrParent(node)) {
                    return true;
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean clicked = findAndClickByDesc(child, screenH, lookingForCloseMiniplayer, depth + 1, budget);
                child.recycle();
                if (clicked) return true;
            }
        }
        return false;
    }

    private boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable()) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        AccessibilityNodeInfo parent = node.getParent();
        int hops = 0;
        while (parent != null && hops < 4) {
            if (parent.isClickable()) {
                boolean ok = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                parent.recycle();
                return ok;
            }
            AccessibilityNodeInfo next = parent.getParent();
            parent.recycle();
            parent = next;
            hops++;
        }
        if (parent != null) parent.recycle();
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private static class StructuralScan {
        boolean hasPlayerAccessibilityMarker = false;
        boolean hasExitFullscreenMarker = false;
        boolean hasMiniPlayerLabel = false;
        boolean hasMainBottomNavBar = false;
        boolean hasDownloadedMarker = false;
        boolean hasTopBrowseToolbar = false;
        boolean hasNavigateUpAtTop = false;
        boolean hasBrowseHeaderTitle = false;
        int watchActionCount = 0;
        int bottomNavCount = 0;
        final Rect detectedPlayerRect = new Rect();
    }

    private void scanStructure(AccessibilityNodeInfo node,
                               int screenW,
                               int screenH,
                               StructuralScan scan,
                               int depth,
                               int[] budget) {
        if (node == null || depth > 22 || budget[0] > 950) return;
        budget[0]++;

        if (node.isVisibleToUser()) {
            CharSequence descSeq = node.getContentDescription();
            CharSequence textSeq = node.getText();
            String desc = descSeq == null ? "" : descSeq.toString().trim();
            String text = textSeq == null ? "" : textSeq.toString().trim();
            String lowerDesc = desc.toLowerCase(Locale.US);
            String lowerText = text.toLowerCase(Locale.US);

            Rect r = new Rect();
            node.getBoundsInScreen(r);

            // Detect top browse page toolbar (Downloads list / History / Watch Later / Settings)
            if (r.top < screenH * 0.14f) {
                if (lowerDesc.equals("navigate up") || lowerDesc.equals("back")) {
                    scan.hasNavigateUpAtTop = true;
                }
                if (lowerText.equals("downloads") || lowerText.equals("history")
                        || lowerText.equals("settings") || lowerText.equals("your videos")
                        || lowerText.equals("playlists") || lowerText.equals("watch later")
                        || lowerText.equals("liked videos")) {
                    scan.hasBrowseHeaderTitle = true;
                }
                if (scan.hasNavigateUpAtTop && scan.hasBrowseHeaderTitle) {
                    scan.hasTopBrowseToolbar = true;
                }
            }

            // Detect Miniplayer explicitly
            if (lowerDesc.contains("expand miniplayer")
                    || lowerDesc.contains("close miniplayer")
                    || (lowerDesc.equals("miniplayer") && r.top > screenH * 0.55f)) {
                scan.hasMiniPlayerLabel = true;
            }

            // Detect Main YouTube Bottom Navigation Bar
            if (r.top >= screenH * 0.82f) {
                if (lowerDesc.equals("home") || lowerDesc.equals("subscriptions")
                        || lowerDesc.equals("library") || lowerDesc.equals("you")
                        || lowerText.equals("home") || lowerText.equals("subscriptions")) {
                    scan.bottomNavCount++;
                    if (scan.bottomNavCount >= 2) {
                        scan.hasMainBottomNavBar = true;
                    }
                }
            }

            // Detect Active Video Player via TalkBack markers (works ONLINE & OFFLINE!)
            if (r.top < screenH * 0.65f) {
                if (lowerDesc.contains("video player")
                        || lowerDesc.equals("play video")
                        || lowerDesc.equals("pause video")
                        || lowerDesc.equals("seek slider")
                        || lowerDesc.equals("enter fullscreen")
                        || lowerDesc.equals("exit fullscreen")
                        || lowerDesc.equals("hide controls")
                        || lowerDesc.equals("minimize")
                        || lowerDesc.equals("collapse")) {
                    scan.hasPlayerAccessibilityMarker = true;
                    if (lowerDesc.equals("exit fullscreen")) {
                        scan.hasExitFullscreenMarker = true;
                    }
                    if (r.width() >= screenW * 0.50f && r.height() > scan.detectedPlayerRect.height()) {
                        scan.detectedPlayerRect.set(r);
                    }
                }
            }

            // Detect Watch Page Action Bar (Online & Offline Downloaded Videos!)
            if (r.top >= screenH * 0.20f && r.top <= screenH * 0.80f) {
                if (lowerDesc.startsWith("like this video")
                        || lowerDesc.equals("dislike this video")
                        || lowerDesc.equals("share")
                        || lowerText.equals("share")
                        || lowerText.equals("download")
                        || lowerText.equals("downloaded")
                        || lowerText.equals("delete")
                        || lowerDesc.contains("downloaded")
                        || lowerDesc.contains("delete from downloads")
                        || lowerDesc.contains("remove from downloads")
                        || lowerDesc.contains("save to playlist")
                        || lowerText.equals("save")
                        || lowerText.equals("subscribe")
                        || lowerText.equals("subscribed")) {
                    scan.watchActionCount++;
                    if (lowerText.equals("downloaded")
                            || lowerDesc.contains("downloaded")
                            || lowerDesc.contains("delete from downloads")
                            || lowerDesc.contains("remove from downloads")
                            || lowerText.equals("available offline")) {
                        scan.hasDownloadedMarker = true;
                    }
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                scanStructure(child, screenW, screenH, scan, depth + 1, budget);
                child.recycle();
            }
        }
    }

    private void collectHeaderBandMetadata(AccessibilityNodeInfo node,
                                           int bandTop,
                                           int bandBottom,
                                           boolean isFullscreen,
                                           Set<String> directTitles,
                                           Set<String> directChannels,
                                           Set<String> headerBand,
                                           int depth,
                                           int[] budget) {
        if (node == null || depth > 26 || budget[0] > 1200) return;
        budget[0]++;

        String resId = node.getViewIdResourceName();
        String lowerId = resId == null ? "" : resId.toLowerCase(Locale.US);

        if (lowerId.contains("time_bar")
                || lowerId.contains("scrubber")
                || lowerId.contains("quick_seek")
                || lowerId.contains("ad_progress")) {
            return;
        }

        if (node.isVisibleToUser()) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);

            if (isFullscreen) {
                if (bounds.top < 240 && (lowerId.contains("title") || node.getText() != null)) {
                    extractNodeStrings(node, directTitles);
                }
            } else {
                if (bounds.top >= bandTop && bounds.top <= bandBottom) {
                    if (lowerId.contains("channel") || lowerId.contains("owner") || lowerId.contains("author")) {
                        extractNodeStrings(node, directChannels);
                    } else if (lowerId.contains("title")) {
                        extractNodeStrings(node, directTitles);
                    } else {
                        extractNodeStrings(node, headerBand);
                    }
                }
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectHeaderBandMetadata(child, bandTop, bandBottom, isFullscreen,
                        directTitles, directChannels, headerBand, depth + 1, budget);
                child.recycle();
            }
        }
    }

    private String pickBestTitle(Set<String> directTitles, Set<String> headerBand, List<String> fallback) {
        for (String t : directTitles) {
            if (t.length() >= 4 && !looksLikeStatsLine(t) && !UI_ACTION_NOISE.matcher(t).matches()) {
                return t;
            }
        }
        for (String h : headerBand) {
            if (h.length() >= 6 && !looksLikeStatsLine(h) && !UI_ACTION_NOISE.matcher(h).matches()) {
                return h;
            }
        }
        for (String f : fallback) {
            if (f.length() >= 4 && !looksLikeStatsLine(f) && !UI_ACTION_NOISE.matcher(f).matches()) {
                return f;
            }
        }
        return "";
    }

    private String pickBestChannel(Set<String> directChannels,
                                   Set<String> headerBand,
                                   List<String> fallback,
                                   String detectedTitle) {
        for (String c : directChannels) {
            String clean = cleanChannelCandidate(c);
            if (!clean.isEmpty() && !clean.equalsIgnoreCase(detectedTitle)) {
                return clean;
            }
        }
        for (String h : headerBand) {
            String lower = h.toLowerCase(Locale.US);
            if (lower.contains("subscriber") || lower.startsWith("go to channel")) {
                String clean = cleanChannelCandidate(h);
                if (!clean.isEmpty() && !clean.equalsIgnoreCase(detectedTitle)) {
                    return clean;
                }
            }
        }
        boolean passedTitle = detectedTitle == null || detectedTitle.isEmpty();
        for (String h : headerBand) {
            if (!passedTitle) {
                if (h.equals(detectedTitle)) passedTitle = true;
                continue;
            }
            if (!looksLikeStatsLine(h) && !UI_ACTION_NOISE.matcher(h).matches()
                    && h.length() >= 2 && h.length() <= 60) {
                String clean = cleanChannelCandidate(h);
                if (!clean.isEmpty() && !clean.equalsIgnoreCase(detectedTitle)) {
                    return clean;
                }
            }
        }
        for (String f : fallback) {
            if (!f.equals(detectedTitle) && !looksLikeStatsLine(f) && !UI_ACTION_NOISE.matcher(f).matches()) {
                String clean = cleanChannelCandidate(f);
                if (!clean.isEmpty()) return clean;
            }
        }
        return "";
    }

    private String cleanChannelCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("(?i)^go to channel\\s*", "");
        s = s.replaceAll("(?i)\\s*[•·|,-]?\\s*[0-9.,]+\\s*[KkMmBb]?\\s*subscribers?.*$", "");
        s = s.replaceAll("(?i)\\s*subscribe[d]?\\s*$", "");
        s = s.trim();
        if (UI_ACTION_NOISE.matcher(s).matches() || looksLikeStatsLine(s)) {
            return "";
        }
        return s;
    }

    private boolean looksLikeStatsLine(String s) {
        String lower = s.toLowerCase(Locale.US).trim();
        if (lower.matches("^[0-9.,]+\\s*[kmb]?\\s*(views?|watching|likes?|comments?|mb|gb|kb).*")) return true;
        if (lower.matches(".*\\b(views|ago|premiered|streamed|saved offline|downloaded)\\b.*") && lower.length() < 60) return true;
        return false;
    }

    private List<AccessibilityNodeInfo> collectYouTubeRoots(AccessibilityService service, String ytPackage) {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    AccessibilityNodeInfo r = win.getRoot();
                    if (r != null) {
                        CharSequence p = r.getPackageName();
                        if (p != null && ytPackage.equals(p.toString())) {
                            roots.add(r);
                        } else {
                            r.recycle();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (roots.isEmpty()) {
            AccessibilityNodeInfo active = service.getRootInActiveWindow();
            if (active != null) {
                CharSequence p = active.getPackageName();
                if (p != null && ytPackage.equals(p.toString())) {
                    roots.add(active);
                } else {
                    active.recycle();
                }
            }
        }
        return roots;
    }

    private void extractNodeStrings(AccessibilityNodeInfo node, Set<String> target) {
        CharSequence text = node.getText();
        if (text != null) addIfUseful(text.toString(), target);
        CharSequence desc = node.getContentDescription();
        if (desc != null) addIfUseful(desc.toString(), target);
    }

    private void addIfUseful(String raw, Set<String> target) {
        if (raw == null) return;
        String trimmed = raw.trim();
        if (trimmed.length() < 2 || trimmed.length() > 220) return;
        if (PLAYER_CONTROL_NOISE.matcher(trimmed).find()) return;
        if (trimmed.matches("^[0-9.,KkMmBb:%\\s]+$")) return;
        target.add(trimmed);
    }

    public static String matchAllowedChannel(String candidateRaw, List<String> allowedChannels) {
        String normCand = normalize(candidateRaw);
        if (normCand.length() < 2) return null;
        String compactCand = normCand.replace(" ", "");

        for (String channel : allowedChannels) {
            String normCh = normalize(channel);
            if (normCh.length() < 2) continue;
            String compactCh = normCh.replace(" ", "");

            if (normCand.contains(normCh)) {
                return channel;
            }
            if (compactCh.length() >= 4 && compactCand.contains(compactCh)) {
                return channel;
            }
            String[] tokens = normCh.split(" ");
            if (tokens.length >= 2) {
                int significant = 0;
                int matched = 0;
                for (String tok : tokens) {
                    if (tok.length() >= 2) {
                        significant++;
                        if (normCand.contains(tok)) matched++;
                    }
                }
                if (significant >= 2 && matched == significant) {
                    return channel;
                }
            }
        }
        return null;
    }

    public static String normalize(String input) {
        if (input == null) return "";
        String s = input.toLowerCase(Locale.US).trim();
        s = s.replace("@", " ");
        s = s.replaceAll("\\bsubscribers?\\b", " ");
        s = s.replaceAll("\\bsubscribe[d]?\\b", " ");
        s = s.replaceAll("\\b-\\s*topic\\b", " ");
        s = s.replaceAll("\\bverified\\b", " ");
        s = NON_ALNUM_PATTERN.matcher(s).replaceAll(" ");
        s = MULTI_SPACE_PATTERN.matcher(s).replaceAll(" ").trim();
        return s;
    }

    private boolean hasAnyVisible(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo n : nodes) {
            if (n != null && n.isVisibleToUser()) return true;
        }
        return false;
    }

    private void recycleAll(List<AccessibilityNodeInfo> list) {
        if (list == null) return;
        for (AccessibilityNodeInfo n : list) {
            if (n != null) {
                try {
                    n.recycle();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
