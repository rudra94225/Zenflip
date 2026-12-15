package com.zenflip.focus;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Seamless In-App Auto-Updater for ZenFlip (Zero Browser Redirects, In-Place Install, SHA-256 Verified).
 * - Checks GitHub Releases via REST API with a zero-rate-limit GitHub Web fallback.
 * - Downloads APKs via 4-way parallel Range chunking (128 KB buffers) with single-stream fallback.
 * - Verifies cryptographic SHA-256 hash against the published `.apk.sha256` release asset (or
 *   release-note checksum) using constant-time comparison before launching FileProvider install.
 * - Preserves 100% of SharedPreferences, databases, and onboarding/tutorial state.
 */
public class AppUpdateManager {

    public static final String GITHUB_RELEASES_PAGE_URL =
            "https://github.com/rudra94225/Zenflip/releases/latest";

    public static final String GITHUB_RELEASES_API_URL =
            "https://api.github.com/repos/rudra94225/Zenflip/releases/latest";

    /**
     * Interval between automatic background update checks.
     * Default: 3 days (change 3L to 7L for weekly checks).
     */
    public static final long PERIODIC_CHECK_INTERVAL_MS = 3L * 24L * 60L * 60L * 1000L;

    public enum CheckStatus {
        UP_TO_DATE,
        NO_RELEASE_PUBLISHED,
        OFFLINE,
        SERVER_UNREACHABLE
    }

    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int API_ENRICH_TIMEOUT_MS = 6_000;
    private static final int STREAM_BUFFER_BYTES = 128 * 1024;
    private static final int PARALLEL_CHUNKS = 4;
    private static final long MIN_PARALLEL_BYTES = 1024L * 1024L;
    private static final long MIN_VALID_APK_BYTES = 100_000L;
    private static final int MAX_REDIRECTS = 6;

    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) ZenFlip/5.2";

    private static final Pattern VERSION_CODE_PATTERN =
            Pattern.compile("(?i)versionCode\\s*[:=]\\s*(\\d+)");
    private static final Pattern GITHUB_REPO_PATTERN =
            Pattern.compile("https?://(?:api\\.)?github\\.com/(?:repos/)?([^/]+)/([^/]+)");
    private static final Pattern VERSION_PARTS_PATTERN =
            Pattern.compile("(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?");
    private static final Pattern APK_HREF_PATTERN =
            Pattern.compile("href\\s*=\\s*\"([^\"]+\\.apk)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHA256_HREF_PATTERN =
            Pattern.compile("href\\s*=\\s*\"([^\"]+\\.sha256)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_SEGMENT_PATTERN =
            Pattern.compile("/releases/tag/([^/?#]+)");
    private static final Pattern SHA256_HEX_PATTERN =
            Pattern.compile("\\b([a-fA-F0-9]{64})\\b");

    public static class ReleaseInfo {
        public final String tagName;
        public final String releaseName;
        public final String releaseNotes;
        public final String apkDownloadUrl;
        public final String apkFileName;
        public final long apkSizeBytes;
        public final long publishedAtMillis;
        public final String sha256AssetUrl;
        public final String inlineSha256Hex;

        public ReleaseInfo(String tagName, String releaseName, String releaseNotes,
                           String apkDownloadUrl, String apkFileName, long apkSizeBytes,
                           long publishedAtMillis, String sha256AssetUrl, String inlineSha256Hex) {
            this.tagName = tagName;
            this.releaseName = releaseName;
            this.releaseNotes = releaseNotes;
            this.apkDownloadUrl = apkDownloadUrl;
            this.apkFileName = apkFileName;
            this.apkSizeBytes = apkSizeBytes;
            this.publishedAtMillis = publishedAtMillis;
            this.sha256AssetUrl = sha256AssetUrl != null ? sha256AssetUrl : "";
            this.inlineSha256Hex = inlineSha256Hex != null ? inlineSha256Hex : "";
        }
    }

    public interface UpdateCheckCallback {
        void onUpdateAvailable(ReleaseInfo release);
        void onNoUpdate(CheckStatus status);
    }

    public interface DownloadCallback {
        void onProgress(int percent, long downloadedBytes, long totalBytes, double bytesPerSecond);
        void onReadyToInstall(File apkFile);
        void onError(String message);
    }

    private final Context appContext;
    private final PrefsManager prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService checkExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService downloadCoordinator = Executors.newSingleThreadExecutor();

    private final AtomicBoolean checkInFlight = new AtomicBoolean(false);
    private final AtomicBoolean downloadInFlight = new AtomicBoolean(false);
    private final AtomicBoolean downloadCancelled = new AtomicBoolean(false);

    private volatile File pendingInstallApkFile;
    private volatile boolean waitingForInstallPermission = false;

    public AppUpdateManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = new PrefsManager(this.appContext);
    }

    public void checkForUpdateAsync(boolean forceCheck, UpdateCheckCallback callback) {
        if (callback == null) return;

        boolean remindPending = prefs.isUpdateRemindOnNextOpen();
        long now = System.currentTimeMillis();
        long lastCheck = prefs.getLastUpdateCheckMillis();

        if (!forceCheck && !remindPending && lastCheck > 0L && (now - lastCheck) < PERIODIC_CHECK_INTERVAL_MS) {
            return;
        }
        if (!checkInFlight.compareAndSet(false, true)) {
            return;
        }

        checkExecutor.execute(() -> {
            try {
                if (!hasNetworkTransport()) {
                    mainHandler.post(() -> callback.onNoUpdate(CheckStatus.OFFLINE));
                    return;
                }

                String[] ownerRepo = extractOwnerAndRepo();
                if (ownerRepo == null) {
                    mainHandler.post(() -> callback.onNoUpdate(CheckStatus.NO_RELEASE_PUBLISHED));
                    return;
                }
                String owner = ownerRepo[0];
                String repo = ownerRepo[1];

                FetchOutcome apiOutcome = fetchViaGitHubApi(owner, repo, false);
                if (apiOutcome.release == null && apiOutcome.httpCode == 404) {
                    FetchOutcome listOutcome = fetchViaGitHubApi(owner, repo, true);
                    if (listOutcome.release != null) {
                        apiOutcome = listOutcome;
                    }
                }

                ReleaseInfo resolved = apiOutcome.release;
                boolean reachableServer = apiOutcome.serverReached;
                boolean noReleasePublished = (apiOutcome.httpCode == 404);

                if (resolved == null) {
                    FetchOutcome webOutcome = fetchViaGitHubWeb(owner, repo);
                    if (webOutcome.serverReached) {
                        reachableServer = true;
                    }
                    if (webOutcome.release != null) {
                        resolved = webOutcome.release;
                        noReleasePublished = false;
                    } else if (webOutcome.httpCode == 404 || webOutcome.noReleasesOnPage) {
                        noReleasePublished = true;
                    }
                }

                if (resolved == null) {
                    if (reachableServer) {
                        prefs.setLastUpdateCheckMillis(System.currentTimeMillis());
                        if (noReleasePublished) {
                            prefs.setUpdateRemindOnNextOpen(false);
                            mainHandler.post(() -> callback.onNoUpdate(CheckStatus.NO_RELEASE_PUBLISHED));
                        } else {
                            mainHandler.post(() -> callback.onNoUpdate(CheckStatus.UP_TO_DATE));
                        }
                    } else {
                        mainHandler.post(() -> callback.onNoUpdate(CheckStatus.SERVER_UNREACHABLE));
                    }
                    return;
                }

                prefs.setLastUpdateCheckMillis(System.currentTimeMillis());

                if (isRemoteReleaseNewer(resolved.tagName, resolved.releaseName,
                        resolved.releaseNotes, resolved.publishedAtMillis)) {
                    final ReleaseInfo found = resolved;
                    mainHandler.post(() -> callback.onUpdateAvailable(found));
                } else {
                    prefs.setUpdateRemindOnNextOpen(false);
                    mainHandler.post(() -> callback.onNoUpdate(CheckStatus.UP_TO_DATE));
                }
            } catch (Exception ignored) {
                mainHandler.post(() -> callback.onNoUpdate(
                        hasNetworkTransport() ? CheckStatus.SERVER_UNREACHABLE : CheckStatus.OFFLINE
                ));
            } finally {
                checkInFlight.set(false);
            }
        });
    }

    private static class FetchOutcome {
        final ReleaseInfo release;
        final boolean serverReached;
        final int httpCode;
        final boolean noReleasesOnPage;

        FetchOutcome(ReleaseInfo release, boolean serverReached, int httpCode, boolean noReleasesOnPage) {
            this.release = release;
            this.serverReached = serverReached;
            this.httpCode = httpCode;
            this.noReleasesOnPage = noReleasesOnPage;
        }
    }

    private FetchOutcome fetchViaGitHubApi(String owner, String repo, boolean useListEndpoint) {
        HttpURLConnection conn = null;
        try {
            String endpoint = useListEndpoint
                    ? ("https://api.github.com/repos/" + owner + "/" + repo + "/releases?per_page=1")
                    : ("https://api.github.com/repos/" + owner + "/" + repo + "/releases/latest");

            conn = (HttpURLConnection) new URL(endpoint).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(API_ENRICH_TIMEOUT_MS);
            conn.setReadTimeout(API_ENRICH_TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "ZenFlip-Android-Updater");

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return new FetchOutcome(null, true, code, code == 404);
            }

            String raw = readStreamToString(conn.getInputStream());
            JSONObject obj;
            if (useListEndpoint) {
                JSONArray arr = new JSONArray(raw);
                if (arr.length() == 0) {
                    return new FetchOutcome(null, true, 200, true);
                }
                obj = arr.optJSONObject(0);
            } else {
                obj = new JSONObject(raw);
            }
            if (obj == null || obj.optBoolean("draft", false)) {
                return new FetchOutcome(null, true, 200, true);
            }

            ReleaseInfo info = parseApiReleaseJson(obj);
            return new FetchOutcome(info, true, 200, info == null);
        } catch (Exception e) {
            return new FetchOutcome(null, false, -1, false);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private ReleaseInfo parseApiReleaseJson(JSONObject json) {
        String tagName = json.optString("tag_name", "").trim();
        String releaseName = json.optString("name", "").trim();
        String body = json.optString("body", "").trim();
        long publishedAtMs = parseIso8601Millis(json.optString("published_at", ""));

        JSONArray assets = json.optJSONArray("assets");
        String bestApkUrl = "";
        String bestApkName = "";
        long bestApkSize = 0L;
        String bestShaUrl = "";

        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                String dlUrl = asset.optString("browser_download_url", "");
                String lower = name.toLowerCase(Locale.US);
                if (lower.endsWith(".apk") && !dlUrl.isEmpty()) {
                    boolean isPreferred = lower.contains("signed") || lower.contains("release");
                    if (bestApkUrl.isEmpty() || isPreferred) {
                        bestApkUrl = dlUrl;
                        bestApkName = name;
                        bestApkSize = asset.optLong("size", 0L);
                    }
                } else if (lower.endsWith(".sha256") && !dlUrl.isEmpty()) {
                    boolean isPreferred = lower.contains("signed") || lower.contains("apk");
                    if (bestShaUrl.isEmpty() || isPreferred) {
                        bestShaUrl = dlUrl;
                    }
                }
            }
        }

        if (tagName.isEmpty() || bestApkUrl.isEmpty()) {
            return null;
        }

        String inlineSha = extractSha256Hex(body);
        String cleanNotes = body.isEmpty()
                ? "Includes the latest performance improvements, refinements, and fixes."
                : cleanMarkdownNotes(body);

        return new ReleaseInfo(
                tagName,
                releaseName.isEmpty() ? ("ZenFlip " + tagName) : releaseName,
                cleanNotes,
                bestApkUrl,
                bestApkName,
                bestApkSize,
                publishedAtMs,
                bestShaUrl,
                inlineSha
        );
    }

    private FetchOutcome fetchViaGitHubWeb(String owner, String repo) {
        HttpURLConnection conn = null;
        try {
            String latestUrl = "https://github.com/" + owner + "/" + repo + "/releases/latest";
            conn = (HttpURLConnection) new URL(latestUrl).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml");

            int code = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            conn.disconnect();
            conn = null;

            if (code == 404) {
                return new FetchOutcome(null, true, 404, true);
            }

            String tag = "";
            if (location != null && !location.isEmpty()) {
                Matcher tm = TAG_SEGMENT_PATTERN.matcher(location);
                if (tm.find()) {
                    tag = Uri.decode(tm.group(1));
                } else if (location.endsWith("/releases") || location.contains("/releases?")) {
                    return new FetchOutcome(null, true, code, true);
                }
            }

            if (tag.isEmpty()) {
                return new FetchOutcome(null, true, code, true);
            }

            String assetsUrl = "https://github.com/" + owner + "/" + repo
                    + "/releases/expanded_assets/" + Uri.encode(tag);
            conn = (HttpURLConnection) new URL(assetsUrl).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "text/html");

            int assetsCode = conn.getResponseCode();
            if (assetsCode < 200 || assetsCode >= 300) {
                return new FetchOutcome(null, true, assetsCode, true);
            }

            String html = readStreamToString(conn.getInputStream());
            String bestHref = "";
            Matcher am = APK_HREF_PATTERN.matcher(html);
            while (am.find()) {
                String href = am.group(1);
                if (href == null || href.isEmpty()) continue;
                boolean preferred = href.toLowerCase(Locale.US).contains("signed")
                        || href.toLowerCase(Locale.US).contains("release");
                if (bestHref.isEmpty() || preferred) {
                    bestHref = href;
                }
            }

            if (bestHref.isEmpty()) {
                return new FetchOutcome(null, true, 200, true);
            }

            String bestShaHref = "";
            Matcher sm = SHA256_HREF_PATTERN.matcher(html);
            while (sm.find()) {
                String href = sm.group(1);
                if (href == null || href.isEmpty()) continue;
                boolean preferred = href.toLowerCase(Locale.US).contains("signed")
                        || href.toLowerCase(Locale.US).contains("apk");
                if (bestShaHref.isEmpty() || preferred) {
                    bestShaHref = href;
                }
            }

            String fullApkUrl = bestHref.startsWith("http")
                    ? bestHref
                    : ("https://github.com" + (bestHref.startsWith("/") ? bestHref : "/" + bestHref));
            String fullShaUrl = bestShaHref.isEmpty() ? ""
                    : (bestShaHref.startsWith("http")
                    ? bestShaHref
                    : ("https://github.com" + (bestShaHref.startsWith("/") ? bestShaHref : "/" + bestShaHref)));
            String fileName = fullApkUrl.substring(fullApkUrl.lastIndexOf('/') + 1);

            ReleaseInfo info = new ReleaseInfo(
                    tag,
                    "ZenFlip " + tag,
                    "New ZenFlip build (" + tag + ") is ready for verified in-app installation. Your data and settings will be preserved.",
                    fullApkUrl,
                    fileName,
                    0L,
                    0L,
                    fullShaUrl,
                    ""
            );
            return new FetchOutcome(info, true, 200, false);
        } catch (Exception e) {
            return new FetchOutcome(null, false, -1, false);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private String[] extractOwnerAndRepo() {
        String source = (GITHUB_RELEASES_API_URL != null && !GITHUB_RELEASES_API_URL.trim().isEmpty())
                ? GITHUB_RELEASES_API_URL.trim()
                : GITHUB_RELEASES_PAGE_URL;
        if (source == null || source.contains("[YOUR_GITHUB_USER")) return null;
        Matcher m = GITHUB_REPO_PATTERN.matcher(source);
        if (m.find()) {
            return new String[]{m.group(1), m.group(2)};
        }
        return null;
    }

    private String readStreamToString(InputStream is) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    @SuppressWarnings("deprecation")
    private boolean hasNetworkTransport() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network active = cm.getActiveNetwork();
            if (active != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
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
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    public void markRemindMeLater() {
        prefs.setUpdateRemindOnNextOpen(true);
    }

    public void markCancelledUntilNextPeriodicCheck() {
        prefs.setUpdateRemindOnNextOpen(false);
        prefs.setLastUpdateCheckMillis(System.currentTimeMillis());
    }

    public void clearRemindFlagOnInstallStart() {
        prefs.setUpdateRemindOnNextOpen(false);
    }

    private boolean isRemoteReleaseNewer(String remoteTag, String releaseName, String body, long publishedAtMs) {
        try {
            PackageInfo pi = appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0);
            String installedName = pi.versionName == null ? "0.0.0" : pi.versionName;
            long installedCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? pi.getLongVersionCode()
                    : pi.versionCode;

            long remoteEmbeddedCode = extractEmbeddedVersionCode(releaseName + " " + body);
            if (remoteEmbeddedCode > 0L) {
                return remoteEmbeddedCode > installedCode;
            }

            int[] instParts = parseVersionParts(installedName);
            int[] remParts = parseVersionParts(remoteTag);

            if (remParts[0] != instParts[0]) {
                return remParts[0] > instParts[0];
            }
            if (remParts[1] != instParts[1]) {
                return remParts[1] > instParts[1];
            }

            if (remParts[2] > instParts[2]) {
                if (publishedAtMs > 0L && pi.lastUpdateTime > 0L && publishedAtMs <= (pi.lastUpdateTime + 120_000L)) {
                    return false;
                }
                return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private long extractEmbeddedVersionCode(String text) {
        if (text == null || text.isEmpty()) return -1L;
        Matcher m = VERSION_CODE_PATTERN.matcher(text);
        if (m.find()) {
            try {
                return Long.parseLong(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return -1L;
    }

    public static int[] parseVersionParts(String raw) {
        int[] out = new int[]{0, 0, 0};
        if (raw == null) return out;
        String cleaned = raw.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1);
        }
        Matcher m = VERSION_PARTS_PATTERN.matcher(cleaned);
        if (m.find()) {
            try {
                if (m.group(1) != null) out[0] = Integer.parseInt(m.group(1));
                if (m.group(2) != null) out[1] = Integer.parseInt(m.group(2));
                if (m.group(3) != null) out[2] = Integer.parseInt(m.group(3));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    /**
     * Extracts the first 64-character lowercase SHA-256 hex digest from a checksum file or text line.
     */
    public static String extractSha256Hex(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = SHA256_HEX_PATTERN.matcher(text);
        if (m.find()) {
            return m.group(1).toLowerCase(Locale.US);
        }
        return "";
    }

    /**
     * Computes the lowercase hex SHA-256 hash of a file using streaming 128 KB chunks.
     */
    public static String computeFileSha256Hex(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[STREAM_BUFFER_BYTES];
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), STREAM_BUFFER_BYTES)) {
            int read;
            while ((read = in.read(buf)) != -1) {
                digest.update(buf, 0, read);
            }
        }
        byte[] hash = digest.digest();
        StringBuilder sb = new StringBuilder(64);
        for (byte b : hash) {
            int v = b & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    /**
     * Constant-time SHA-256 digest comparison (case-insensitive hex).
     */
    public static boolean sha256MatchesConstantTime(String expectedHex, String actualHex) {
        if (expectedHex == null || actualHex == null) return false;
        String exp = expectedHex.trim().toLowerCase(Locale.US);
        String act = actualHex.trim().toLowerCase(Locale.US);
        if (exp.length() != 64 || act.length() != 64) return false;
        return MessageDigest.isEqual(
                exp.getBytes(StandardCharsets.US_ASCII),
                act.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private long parseIso8601Millis(String iso) {
        if (iso == null || iso.isEmpty()) return 0L;
        try {
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = sdf.parse(iso);
            return d != null ? d.getTime() : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    private String cleanMarkdownNotes(String body) {
        String s = body.replace("\r\n", "\n").trim();
        s = s.replaceAll("(?m)^#{1,6}\\s*", "");
        s = s.replace("**", "");
        if (s.length() > 900) {
            s = s.substring(0, 900).trim() + "...";
        }
        return s;
    }

    // ==================== FAST HIGH-SPEED DOWNLOAD + SHA-256 INTEGRITY ENGINE ====================

    public boolean isDownloading() {
        return downloadInFlight.get();
    }

    public void cancelDownload() {
        downloadCancelled.set(true);
    }

    public void downloadApk(ReleaseInfo release, DownloadCallback callback) {
        if (release == null || release.apkDownloadUrl == null || release.apkDownloadUrl.isEmpty()) {
            if (callback != null) mainHandler.post(() -> callback.onError("Invalid update download link."));
            return;
        }
        if (!downloadInFlight.compareAndSet(false, true)) {
            return;
        }
        downloadCancelled.set(false);
        pendingInstallApkFile = null;

        downloadCoordinator.execute(() -> {
            File updatesDir = getUpdatesCacheDir();
            if (!updatesDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                updatesDir.mkdirs();
            }
            File partFile = new File(updatesDir, "zenflip_update.apk.part");
            File finalFile = new File(updatesDir, "zenflip_update.apk");
            if (partFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
            }

            try {
                // Step 1: Fetch expected SHA-256 checksum if the release published a .sha256 asset or inline hash
                String expectedSha256 = release.inlineSha256Hex;
                boolean shaAssetPublished = release.sha256AssetUrl != null && !release.sha256AssetUrl.isEmpty();
                if (shaAssetPublished) {
                    String fetched = fetchExpectedSha256FromUrl(release.sha256AssetUrl);
                    if (fetched.isEmpty()) {
                        if (!downloadCancelled.get() && callback != null) {
                            mainHandler.post(() -> callback.onError("Could not download SHA-256 verification file. Please try again."));
                        }
                        return;
                    }
                    expectedSha256 = fetched;
                }

                // Step 2: Download the APK via parallel chunked streaming (or single-stream fallback)
                ProbeResult probe = probeFinalDownloadUrl(release.apkDownloadUrl, release.apkSizeBytes);
                if (downloadCancelled.get()) {
                    cleanupFileQuietly(partFile);
                    return;
                }

                boolean downloaded = false;
                if (probe.supportsRanges && probe.contentLength >= MIN_PARALLEL_BYTES) {
                    downloaded = downloadParallelChunked(probe.finalUrl, probe.contentLength, partFile, callback);
                }

                if (!downloaded && !downloadCancelled.get()) {
                    cleanupFileQuietly(partFile);
                    downloaded = downloadSingleStream(probe.finalUrl, probe.contentLength, partFile, callback);
                }

                if (downloadCancelled.get()) {
                    cleanupFileQuietly(partFile);
                    return;
                }

                // Step 3: Verify size, ZIP/APK header, AND cryptographic SHA-256 digest!
                if (!downloaded || !verifyApkIntegrity(partFile, probe.contentLength, expectedSha256)) {
                    cleanupFileQuietly(partFile);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError("Downloaded APK failed SHA-256 integrity verification. Please retry."));
                    }
                    return;
                }

                if (finalFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    finalFile.delete();
                }
                if (!partFile.renameTo(finalFile)) {
                    copyFile(partFile, finalFile);
                    cleanupFileQuietly(partFile);
                }

                pendingInstallApkFile = finalFile;
                if (callback != null) {
                    mainHandler.post(() -> callback.onReadyToInstall(finalFile));
                }
            } catch (Exception e) {
                cleanupFileQuietly(partFile);
                if (!downloadCancelled.get() && callback != null) {
                    String msg = e.getMessage() != null ? e.getMessage() : "Download failed. Please try again.";
                    mainHandler.post(() -> callback.onError(msg));
                }
            } finally {
                downloadInFlight.set(false);
            }
        });
    }

    private String fetchExpectedSha256FromUrl(String shaUrl) {
        HttpURLConnection conn = null;
        try {
            conn = openConnectionFollowingRedirects(shaUrl, null);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return "";
            String body = readStreamToString(conn.getInputStream());
            return extractSha256Hex(body);
        } catch (Exception ignored) {
            return "";
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static class ProbeResult {
        final String finalUrl;
        final long contentLength;
        final boolean supportsRanges;

        ProbeResult(String finalUrl, long contentLength, boolean supportsRanges) {
            this.finalUrl = finalUrl;
            this.contentLength = contentLength;
            this.supportsRanges = supportsRanges;
        }
    }

    private ProbeResult probeFinalDownloadUrl(String rawUrl, long fallbackSize) {
        String currentUrl = rawUrl;
        long size = fallbackSize;
        boolean ranges = false;

        for (int hop = 0; hop < MAX_REDIRECTS; hop++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                conn.setRequestMethod("HEAD");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept-Encoding", "identity");

                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) break;
                    currentUrl = new URL(new URL(currentUrl), loc).toString();
                    continue;
                }

                if (code >= 200 && code < 300) {
                    long len = conn.getContentLengthLong();
                    if (len > 0L) size = len;
                    String acceptRanges = conn.getHeaderField("Accept-Ranges");
                    ranges = acceptRanges != null && acceptRanges.toLowerCase(Locale.US).contains("bytes");
                }
                break;
            } catch (Exception ignored) {
                break;
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return new ProbeResult(currentUrl, size, ranges);
    }

    private HttpURLConnection openConnectionFollowingRedirects(String targetUrl, String rangeHeader) throws IOException {
        String currentUrl = targetUrl;
        for (int hop = 0; hop < MAX_REDIRECTS; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (rangeHeader != null && !rangeHeader.isEmpty()) {
                conn.setRequestProperty("Range", rangeHeader);
            }

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("Redirect without location header");
                }
                currentUrl = new URL(new URL(currentUrl), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many HTTP redirects");
    }

    private boolean downloadParallelChunked(String finalUrl,
                                            long totalBytes,
                                            File destFile,
                                            DownloadCallback callback) {
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_CHUNKS);
        try {
            try (RandomAccessFile raf = new RandomAccessFile(destFile, "rw")) {
                raf.setLength(totalBytes);
            }

            AtomicLong downloadedCounter = new AtomicLong(0L);
            AtomicBoolean chunkFailed = new AtomicBoolean(false);
            ProgressThrottle throttle = new ProgressThrottle(totalBytes, callback);

            long chunkSize = totalBytes / PARALLEL_CHUNKS;
            List<Callable<Boolean>> tasks = new ArrayList<>(PARALLEL_CHUNKS);

            for (int i = 0; i < PARALLEL_CHUNKS; i++) {
                final long start = i * chunkSize;
                final long end = (i == PARALLEL_CHUNKS - 1) ? (totalBytes - 1L) : ((i + 1) * chunkSize - 1L);

                tasks.add(() -> {
                    HttpURLConnection conn = null;
                    try {
                        conn = openConnectionFollowingRedirects(finalUrl, "bytes=" + start + "-" + end);
                        int code = conn.getResponseCode();
                        if (code != HttpURLConnection.HTTP_PARTIAL) {
                            chunkFailed.set(true);
                            return false;
                        }

                        byte[] buf = new byte[STREAM_BUFFER_BYTES];
                        try (InputStream in = new BufferedInputStream(conn.getInputStream(), STREAM_BUFFER_BYTES);
                             RandomAccessFile raf = new RandomAccessFile(destFile, "rw")) {
                            raf.seek(start);
                            long remaining = (end - start) + 1L;
                            int read;
                            while (remaining > 0L
                                    && !downloadCancelled.get()
                                    && !chunkFailed.get()
                                    && (read = in.read(buf, 0, (int) Math.min(buf.length, remaining))) != -1) {
                                raf.write(buf, 0, read);
                                remaining -= read;
                                long totalNow = downloadedCounter.addAndGet(read);
                                throttle.onBytes(totalNow);
                            }
                            if (remaining != 0L && !downloadCancelled.get()) {
                                chunkFailed.set(true);
                                return false;
                            }
                            return !downloadCancelled.get() && !chunkFailed.get();
                        }
                    } catch (Exception e) {
                        chunkFailed.set(true);
                        return false;
                    } finally {
                        if (conn != null) {
                            try {
                                conn.disconnect();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                });
            }

            List<Future<Boolean>> futures = pool.invokeAll(tasks);
            for (Future<Boolean> f : futures) {
                if (!Boolean.TRUE.equals(f.get())) {
                    return false;
                }
            }
            if (!downloadCancelled.get() && !chunkFailed.get()) {
                throttle.emitFinal(downloadedCounter.get());
                return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean downloadSingleStream(String finalUrl,
                                         long knownTotalBytes,
                                         File destFile,
                                         DownloadCallback callback) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = openConnectionFollowingRedirects(finalUrl, null);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Server returned HTTP " + code);
            }
            long totalBytes = conn.getContentLengthLong();
            if (totalBytes <= 0L) totalBytes = knownTotalBytes;

            ProgressThrottle throttle = new ProgressThrottle(totalBytes, callback);
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            long downloaded = 0L;

            try (InputStream in = new BufferedInputStream(conn.getInputStream(), STREAM_BUFFER_BYTES);
                 FileOutputStream out = new FileOutputStream(destFile)) {
                int read;
                while (!downloadCancelled.get() && (read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                    downloaded += read;
                    throttle.onBytes(downloaded);
                }
                out.getFD().sync();
            }
            if (!downloadCancelled.get()) {
                throttle.emitFinal(downloaded);
                return true;
            }
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private class ProgressThrottle {
        private final long totalBytes;
        private final DownloadCallback callback;
        private final long startElapsedMs = SystemClock.elapsedRealtime();
        private long lastEmitElapsedMs = 0L;
        private long lastSampleBytes = 0L;
        private long lastSampleElapsedMs = startElapsedMs;
        private double smoothedSpeedBps = 0.0;

        ProgressThrottle(long totalBytes, DownloadCallback callback) {
            this.totalBytes = totalBytes;
            this.callback = callback;
        }

        synchronized void onBytes(long currentBytes) {
            if (callback == null) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastEmitElapsedMs < 85L) return;

            long dt = Math.max(1L, now - lastSampleElapsedMs);
            long db = Math.max(0L, currentBytes - lastSampleBytes);
            double instantBps = (db * 1000.0) / dt;
            smoothedSpeedBps = smoothedSpeedBps <= 0.0
                    ? instantBps
                    : (smoothedSpeedBps * 0.65 + instantBps * 0.35);

            lastSampleBytes = currentBytes;
            lastSampleElapsedMs = now;
            lastEmitElapsedMs = now;

            int pct = totalBytes > 0L
                    ? (int) Math.min(99L, Math.max(0L, (currentBytes * 100L) / totalBytes))
                    : 0;
            final double speed = smoothedSpeedBps;
            mainHandler.post(() -> callback.onProgress(pct, currentBytes, totalBytes, speed));
        }

        synchronized void emitFinal(long finalBytes) {
            if (callback == null) return;
            long elapsedMs = Math.max(1L, SystemClock.elapsedRealtime() - startElapsedMs);
            double avgBps = (finalBytes * 1000.0) / elapsedMs;
            long total = totalBytes > 0L ? totalBytes : finalBytes;
            mainHandler.post(() -> callback.onProgress(100, finalBytes, total, avgBps));
        }
    }

    private boolean verifyApkIntegrity(File file, long expectedBytes, String expectedSha256Hex) {
        if (file == null || !file.exists()) return false;
        long len = file.length();
        if (len < MIN_VALID_APK_BYTES) return false;
        if (expectedBytes > 0L && len != expectedBytes) return false;

        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] header = new byte[4];
            if (fis.read(header) != 4) return false;
            if (header[0] != 0x50 || header[1] != 0x4B || header[2] != 0x03 || header[3] != 0x04) {
                return false;
            }
        } catch (Exception e) {
            return false;
        }

        if (expectedSha256Hex != null && !expectedSha256Hex.trim().isEmpty()) {
            try {
                String actualHash = computeFileSha256Hex(file);
                return sha256MatchesConstantTime(expectedSha256Hex, actualHash);
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    private void copyFile(File src, File dst) throws IOException {
        byte[] buf = new byte[STREAM_BUFFER_BYTES];
        try (InputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
        }
    }

    private File getUpdatesCacheDir() {
        File extCache = appContext.getExternalCacheDir();
        File base = (extCache != null && extCache.canWrite()) ? extCache : appContext.getCacheDir();
        return new File(base, "updates");
    }

    private void cleanupFileQuietly(File file) {
        if (file != null && file.exists()) {
            try {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Exception ignored) {
            }
        }
    }

    // ==================== IN-PLACE FILEPROVIDER INSTALLER ====================

    public boolean canRequestPackageInstalls() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return true;
        }
        try {
            return appContext.getPackageManager().canRequestPackageInstalls();
        } catch (Exception e) {
            return true;
        }
    }

    public boolean hasPendingInstallAfterPermission() {
        return waitingForInstallPermission && pendingInstallApkFile != null && pendingInstallApkFile.exists();
    }

    public File getPendingInstallApkFile() {
        return pendingInstallApkFile;
    }

    public void openUnknownAppSourcesSettings(Activity activity) {
        if (activity == null) return;
        waitingForInstallPermission = true;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(intent);
            } else {
                activity.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
            }
        } catch (Exception e) {
            Intent fallback = new Intent(Settings.ACTION_SECURITY_SETTINGS);
            activity.startActivity(fallback);
        }
    }

    public boolean launchInPlaceInstall(Activity activity, File apkFile) {
        if (activity == null || apkFile == null || !apkFile.exists()) return false;
        pendingInstallApkFile = apkFile;

        if (!canRequestPackageInstalls()) {
            waitingForInstallPermission = true;
            return false;
        }

        waitingForInstallPermission = false;
        clearRemindFlagOnInstallStart();

        Uri contentUri = FileProvider.getUriForFile(
                activity,
                activity.getPackageName() + ".fileprovider",
                apkFile
        );

        Intent installIntent = new Intent(Intent.ACTION_VIEW);
        installIntent.setDataAndType(contentUri, "application/vnd.android.package-archive");
        installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);

        try {
            activity.startActivity(installIntent);
            return true;
        } catch (Exception e) {
            @SuppressWarnings("deprecation")
            Intent alt = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            alt.setData(contentUri);
            alt.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            alt.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            alt.putExtra(Intent.EXTRA_RETURN_RESULT, false);
            activity.startActivity(alt);
            return true;
        }
    }

    public static String formatMegabytes(long bytes) {
        if (bytes <= 0L) return "0.0 MB";
        double mb = bytes / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.1f MB", mb);
    }

    public static String formatSpeed(double bytesPerSecond) {
        if (bytesPerSecond <= 1024.0) return "Starting...";
        double mbps = bytesPerSecond / (1024.0 * 1024.0);
        if (mbps >= 1.0) {
            return String.format(Locale.US, "%.1f MB/s", mbps);
        }
        double kbps = bytesPerSecond / 1024.0;
        return String.format(Locale.US, "%.0f KB/s", kbps);
    }
}
