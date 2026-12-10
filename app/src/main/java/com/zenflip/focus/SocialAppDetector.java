package com.zenflip.focus;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Telephony;
import android.telecom.TelecomManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Safe Social Media Default Detector:
 * - NEVER auto-blocks Phone/Dialer, Contacts, Messages/SMS, Live Transcribe, Settings,
 *   Clock, Calculator, Camera, Gallery, Files, System UI, Launchers, Keyboards,
 *   Accessibility tools, or any ApplicationInfo.FLAG_SYSTEM core utility app.
 * - Auto-blocks ONLY explicitly matched high-distraction social/short-video apps.
 * - Keeps YouTube and Instagram set to Shorts/Reels-only blocking (NOT full-app block).
 */
public class SocialAppDetector {

    public static final Set<String> YOUTUBE_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube",
            "com.vanced.android.youtube"
    ));

    public static final Set<String> INSTAGRAM_PACKAGES = new HashSet<>(Arrays.asList(
            "com.instagram.android",
            "com.instagram.lite"
    ));

    // Strictly curated high-distraction social & short-form video apps ONLY
    private static final Set<String> CURATED_DISTRACTION_PACKAGES = new HashSet<>(Arrays.asList(
            "com.zhiliaoapp.musically",          // TikTok
            "com.ss.android.ugc.trill",          // TikTok Asia
            "com.zhiliaoapp.musically.go",       // TikTok Lite
            "com.snapchat.android",              // Snapchat
            "com.facebook.katana",               // Facebook
            "com.facebook.lite",                 // Facebook Lite
            "com.twitter.android",               // X / Twitter
            "com.twitter.android.lite",          // X Lite
            "com.reddit.frontpage",              // Reddit
            "com.instagram.barcelona",           // Threads
            "com.pinterest",                     // Pinterest
            "com.pinterest.twa",                 // Pinterest Lite
            "in.mohalla.sharechat",              // ShareChat
            "in.mohalla.video",                  // Moj
            "com.eterno.shortvideos",            // Josh
            "io.chingari.app",                   // Chingari
            "com.next.innovation.takatak",       // MX TakaTak
            "com.next.innovation.takatak.lite",  // MX TakaTak Lite
            "com.tumblr",                        // Tumblr
            "com.quora.android",                 // Quora
            "com.discord",                       // Discord
            "org.telegram.messenger",            // Telegram
            "org.telegram.messenger.web",        // Telegram Web
            "tv.twitch.android.app",             // Twitch
            "com.kwai.video"                     // Kwai
    ));

    // Essential system/utility packages & keywords explicitly protected from default auto-blocking
    private static final String[] PROTECTED_KEYWORDS = new String[]{
            "dialer", "telecom", "incallui", "contacts", "messaging", "mms", "sms",
            "livetranscribe", "hearing.caption", "accessibility", "talkback", "switchaccess",
            "systemui", "settings", "launcher", "trebuchet", "inputmethod", "keyboard",
            "gboard", "swiftkey", "deskclock", "clock", "calculator", "camera",
            "gallery", "photos", "documentsui", "files", "filemanager", "calendar",
            "packageinstaller", "wellbeing", "digitalwellbeing", "emergency"
    };

    private static final Set<String> EXPLICIT_PROTECTED_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.audio.hearing.visualization.accessibility.scribe", // Live Transcribe
            "com.google.android.marvin.talkback",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.dialer",
            "com.google.android.contacts",
            "com.android.contacts",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.android.settings",
            "com.android.systemui",
            "com.google.android.deskclock",
            "com.android.deskclock",
            "com.google.android.calculator",
            "com.android.calculator2",
            "com.google.android.GoogleCamera",
            "com.android.camera",
            "com.android.camera2",
            "com.google.android.apps.photos",
            "com.google.android.apps.nbu.files",
            "com.android.documentsui",
            "com.google.android.inputmethod.latin"
    ));

    public static Set<String> getDynamicallyProtectedPackages(Context context) {
        Set<String> protectedPkgs = new HashSet<>(EXPLICIT_PROTECTED_PACKAGES);
        protectedPkgs.add(context.getPackageName());

        PackageManager pm = context.getPackageManager();

        // Default SMS app
        try {
            String smsPkg = Telephony.Sms.getDefaultSmsPackage(context);
            if (smsPkg != null) protectedPkgs.add(smsPkg);
        } catch (Exception ignored) {
        }

        // Default Dialer app
        try {
            TelecomManager tm = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
            if (tm != null && tm.getDefaultDialerPackage() != null) {
                protectedPkgs.add(tm.getDefaultDialerPackage());
            }
        } catch (Exception ignored) {
        }

        // Default Home / Launcher apps
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> launchers = pm.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo ri : launchers) {
                if (ri.activityInfo != null) {
                    protectedPkgs.add(ri.activityInfo.packageName);
                }
            }
        } catch (Exception ignored) {
        }

        // Installed Keyboards / Input Methods
        try {
            InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                for (InputMethodInfo imi : imm.getInputMethodList()) {
                    protectedPkgs.add(imi.getPackageName());
                }
            }
        } catch (Exception ignored) {
        }

        return protectedPkgs;
    }

    public static boolean isProtectedSystemOrUtilityApp(ApplicationInfo ai, Set<String> dynamicProtected) {
        if (ai == null || ai.packageName == null) return true;
        String pkg = ai.packageName;
        if (dynamicProtected.contains(pkg)) return true;

        // Protect all core FLAG_SYSTEM / updated system utility apps
        boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
        if (isSystem) return true;

        String lower = pkg.toLowerCase(Locale.US);
        for (String kw : PROTECTED_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    /**
     * Removes any system or essential utility app that might have been accidentally blocked earlier,
     * and applies safe default rules for explicitly curated social media apps.
     */
    public static int applySmartDefaults(Context context, PrefsManager prefs) {
        PackageManager pm = context.getPackageManager();
        Set<String> dynamicProtected = getDynamicallyProtectedPackages(context);
        List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);

        Set<String> blocked = prefs.getBlockedApps();

        // Step 1: Purge any protected/system utility app from the blocked set
        for (ApplicationInfo ai : installed) {
            if (isProtectedSystemOrUtilityApp(ai, dynamicProtected)) {
                blocked.remove(ai.packageName);
            }
        }

        // Step 2: Explicitly ensure YouTube & Instagram are Shorts/Reels-only (NOT full-app block)
        blocked.removeAll(YOUTUBE_PACKAGES);
        blocked.removeAll(INSTAGRAM_PACKAGES);

        // Step 3: Auto-block ONLY explicitly matched high-distraction non-system social apps
        int autoBlockedCount = 0;
        for (ApplicationInfo ai : installed) {
            String pkg = ai.packageName;
            if (isProtectedSystemOrUtilityApp(ai, dynamicProtected)) continue;
            if (pm.getLaunchIntentForPackage(pkg) == null) continue;
            if (YOUTUBE_PACKAGES.contains(pkg) || INSTAGRAM_PACKAGES.contains(pkg)) continue;

            if (CURATED_DISTRACTION_PACKAGES.contains(pkg)) {
                if (blocked.add(pkg)) {
                    autoBlockedCount++;
                }
            }
        }

        prefs.setBlockedApps(blocked);
        prefs.setBlockShorts(true);
        prefs.setBlockReels(true);
        prefs.setDefaultsV3Initialized(true);
        return autoBlockedCount;
    }
}
