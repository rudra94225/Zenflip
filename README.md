<div align="center">

# ZenFlip

**Pure AMOLED Flip Clock, On-Device Focus Shield, Offline YouTube Auto-Focus & Live Study Challengers for Android.**

[![Build Signed Release APK](https://github.com/rudra94225/Zenflip/actions/workflows/build-apk.yml/badge.svg)](https://github.com/rudra94225/Zenflip/actions/workflows/build-apk.yml)
[![Latest Release](https://img.shields.io/github/v/release/rudra94225/Zenflip?color=34D399&label=Release)](https://github.com/rudra94225/Zenflip/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-F5F7FA.svg)](LICENSE)
[![Language: Java 17](https://img.shields.io/badge/Java-17-FBBF24.svg)](https://openjdk.org/)
[![Platform: Android 7.0+](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-34D399.svg)](https://developer.android.com/)

</div>

---

## Overview

**ZenFlip** (`com.zenflip.focus`) is a distraction-free Android study and focus app built around a pure `#000000` AMOLED aesthetic and Liquid Glass UI. It combines a 3D mechanical flip clock with an on-device Accessibility Focus Shield, an instant offline YouTube educational video classifier, an offline-first study leaderboard, and a SHA-256 verified in-app updater.

### Key Features

#### Flip Clock & Idle Zen Mode
- **3D Mechanical Flip Clock:** Custom `FlipDigitView` with hardware-accelerated flip animations, portrait & landscape layouts, tabular numerals (`tnum`), and pure `#000000` AMOLED surfaces.
- **Timer & Counter Modes:** Switch between countdown Timer and count-up Counter (Stopwatch) modes using a tactile `WheelPickerView` with low-latency `SoundPool` detent clicks and haptic feedback.
- **2-Second Idle Zen Mode:** Automatically fades UI chrome and scales the clock safely inside display-cutout bounds after 2 seconds of inactivity during active sessions.
- **Persistent Foreground Tracking:** `FocusTimerService` tracks sessions using a monotonic wall clock with a live notification indicator.

#### Focus Shield & App Limits
- **Targeted Short-Form Blocking:** Blocks **YouTube Shorts** and **Instagram Reels** without blocking Instagram DMs, chats, normal feed, or profiles.
- **Full App Blocker & Daily Caps:** Lock distracting apps completely or set custom per-app daily usage limits powered by Android `UsageStatsManager`.
- **Safe Smart Defaults:** `SocialAppDetector` auto-blocks curated distraction apps while explicitly protecting system and utility apps (Dialer, SMS, Contacts, Launchers, Keyboards, Live Transcribe, Settings, etc.).
- **Always Active or Session-Only:** Enforce the shield 24/7 or only while a focus session is running.
- **Instant AMOLED Shield Overlay:** Full-screen overlay shield that pauses media playback and requests transient audio focus so YouTube PiP mini-players do not leak through.

#### 100% Offline YouTube Auto-Focus Engine
- **Zero-API On-Device Classifier:** `OfflineEduClassifier` classifies YouTube videos in `<1ms` with zero network calls, working identically on **online streams and offline downloaded videos**.
- **Automatic Study Tracking:** Starts background Auto-Focus automatically when an educational lecture is detected and commits exact elapsed time to your daily total and rank; stops automatically when you leave YouTube.
- **Non-Educational Video Blocker:** Explains why a video was flagged and cleanly closes the video (including YouTube's internal floating miniplayer) before returning to YouTube Home.
- **Built-In Classifier Tester:** Test any video title offline directly inside the Study tab, or toggle live inspector toasts.

#### Offline-First Cloud Challengers & Leaderboard
- **UID-Locked Firebase Security:** Powered by Firebase Realtime Database and Anonymous Auth. Every user's private data (`users/{auth.uid}`), leaderboard row (`app_challengers/{date}/{auth.uid}`), and username claim (`usernames/{usernameKey}.ownerUid`) are strictly locked to their Firebase `auth.uid` by `database.rules.json` so no other user can read private records or overwrite another user's score or profile.
- **Local-Only Email Handling:** Your email is never sent to Firebase RTDB (not even as an unsalted hash). It stays strictly on your device to derive a domain-salted local default Profile ID (`ZF-XXXXXX`).
- **Globally Unique Usernames:** Enforced via atomic Firebase RTDB transactions (`usernames/{usernameKey}`) with lookalike and bot-name collision protection.
- **Exam Filters & 9 Offline Study Bots:** Filter live rankings by `All`, `Boards`, `JEE`, `NEET`, `UPSC`, `GATE`, `CA`, `Med`, `Coding`, or `General`, alongside 9 humanized offline study bots (`BotChallengerEngine`) with IST midnight rollover.

#### SHA-256 Verified In-App Auto-Updater & Guided Onboarding
- **Dual-Engine In-App Updater:** Checks GitHub Releases every 3 days (or manually via **Study → Check for Updates**) via REST API with a zero-rate-limit GitHub Web fallback, downloads APKs using 4-way parallel Range chunking, verifies the published **SHA-256 checksum** (`MessageDigest.isEqual`) + file size + ZIP header, and launches in-place `FileProvider` installation while preserving all user data and tutorial completion state.
- **3-Step Onboarding:** Guided Profile setup, interactive Permissions Hub, and a 6-step Spotlight Tutorial (replayable anytime from **Study → Replay App Guide**).

---

## Permissions & Privacy Transparency

ZenFlip requires elevated Android permissions to block distractions across apps. Here is an exact breakdown of what each permission reads and what stays strictly on your device:

| Permission | Why It Is Needed | Leaves Your Device? |
| :--- | :--- | :--- |
| **Accessibility Service** (`BIND_ACCESSIBILITY_SERVICE`) | Detects foreground app switches, YouTube Shorts / Instagram Reels containers, and current YouTube video titles/channels for offline study classification. | **No.** Video titles, channel names, and screen content are processed in memory on-device (`OfflineEduClassifier`) and are never logged to the cloud. |
| **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) | Renders the full-screen AMOLED block shield cleanly over blocked apps and non-study YouTube videos. | **No.** |
| **Usage Access** (`PACKAGE_USAGE_STATS`) | Reads today's per-app foreground time locally to enforce your custom daily app limits. | **No.** App usage durations stay strictly on-device. |
| **Installed Apps List** (`QUERY_ALL_PACKAGES`) | Populates the Shield app-picker list and protects essential system apps from accidental blocking. | **No.** Your installed apps list never leaves your phone. |
| **Foreground Service & Notifications** (`FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`) | Keeps the focus timer and YouTube Auto-Focus running reliably with an ongoing notification. | **No.** |
| **Install Unknown Apps** (`REQUEST_INSTALL_PACKAGES`) | Allows the in-app updater to install SHA-256 verified release APKs directly over the existing app. | **No.** |
| **Local Backup Disabled** (`android:allowBackup="false"`) | Prevents private local preferences and auth state from being extracted via ADB or cloud backup dumps. | **No.** |

**What syncs to Firebase (only when Cloud Sync is enabled):**
- Your public display username, `ZF-XXXXXX` Profile ID, selected exam tag, timer/shield toggle preferences, and daily total study seconds.
- **Never synced:** YouTube video titles/history, installed apps, app usage stats, or your email address.

---

## Tech Stack & Architecture

- **Language:** Java 17
- **Build System:** Gradle 8.7, Android Gradle Plugin (AGP) `8.5.2`
- **Android SDK:** `minSdk 24` (Android 7.0) | `compileSdk 35` | `targetSdk 35` (Compatible through Android 17)
- **UI & Motion:** AndroidX AppCompat (`1.7.0`), Material Components (`1.12.0`), ConstraintLayout (`2.1.4`), RecyclerView (`1.3.2`), DynamicAnimation Spring Physics (`1.0.0`), Lifecycle ViewModel/LiveData (`2.8.6`), Android 12+ `RenderEffect` backdrop blur
- **Testing:** JUnit 4 (`4.13.2`) unit test suite executed automatically in CI (`gradle testDebugUnitTest`)
- **Cloud Backend (Optional):** Firebase BoM (`33.5.1`) — `firebase-auth` (Anonymous Auth) & `firebase-database` (Realtime Database with strict `auth.uid` ownership rules in `database.rules.json`)

### Project Structure

```text
Zenflip/
├── .github/workflows/
│   ├── build-apk.yml              # Manual CI/CD: Runs unit tests, builds signed APK + .sha256 & publishes Release
│   └── bundle.yml                 # Manual workflow to bundle codebase into a single text file
├── scripts/
│   └── zenflip_payment_verifier.gs # Server-side Google Apps Script for tamper-proof receipt verification
├── app/
│   ├── build.gradle               # App config (com.zenflip.focus, minSdk 24, targetSdk 35, v1+v2 signing)
│   ├── proguard-rules.pro         # ProGuard keep rules for ChallengerEntry
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/com/zenflip/focus/
│       │   │   ├── MainActivity.java              # 4-tab host (Clock, Shield, Study, Rank)
│       │   │   ├── FlipDigitView.java             # Custom 3D mechanical flip clock view
│       │   │   ├── WheelPickerView.java           # Tactile mechanical time dial with SoundPool
│       │   │   ├── FocusTimerService.java         # Foreground timer & YouTube Auto-Focus service
│       │   │   ├── FocusAccessibilityService.java # App blocker, Shorts/Reels & YT monitor
│       │   │   ├── YouTubeChannelInspector.java   # Online & offline YouTube UI metadata extractor
│       │   │   ├── OfflineEduClassifier.java      # On-device <1ms educational video classifier
│       │   │   ├── ShieldOverlayManager.java      # Full-screen AMOLED overlay & media pause
│       │   │   ├── SocialAppDetector.java         # Safe social defaults & system app protection
│       │   │   ├── CloudSyncManager.java          # auth.uid-locked offline-first Firebase sync engine
│       │   │   ├── BotChallengerEngine.java       # 9 humanized offline study bots (IST rollover)
│       │   │   ├── AccountIdentity.java           # Pure-Java username validation & salted local IDs
│       │   │   ├── AppUpdateManager.java          # Parallel-chunked + SHA-256 verified auto-updater
│       │   │   ├── SupportDeveloperManager.java   # Server-verified support & tiered hide engine
│       │   │   └── ...                            # Dialogs, ViewModel, PrefsManager, ZenMotion
│       │   └── res/                               # Portrait & landscape layouts, drawables, themes, XML
│       └── test/java/com/zenflip/focus/           # JUnit 4 automated unit test suites
├── database.rules.json            # Strict auth.uid ownership & server-only receipt Firebase RTDB rules
├── RELEASE_NOTES.md               # Release changelog injected automatically into GitHub Releases
├── LICENSE                        # MIT License
└── build.gradle / settings.gradle / gradle.properties
```

---

## Installation & Usage

### For End Users
1. Download the latest signed APK from [**GitHub Releases**](https://github.com/rudra94225/Zenflip/releases/latest).
2. Install the APK on your Android 7.0+ device (allow *Install unknown apps* if prompted).
3. Complete the 3-step in-app onboarding:
   - Enter your details and pick a unique username.
   - Enable **Focus Shield Engine** (Accessibility) and **Instant Shield Overlay** (Draw over other apps) for full blocking and YouTube Auto-Focus.
   - Optionally grant **Usage Access** (for per-app daily limits) and **Unrestricted Battery**.
4. Future updates can be checked, SHA-256 verified, and installed directly inside the app via **Study → Check for Updates**.

### For Developers (Build & Test from Source)

1. **Clone the repository:**
   ```bash
   git clone https://github.com/rudra94225/Zenflip.git
   cd Zenflip
   ```

2. **Run Automated Unit Tests:**
   ```bash
   gradle testDebugUnitTest
   ```

3. **Optional — Configure Firebase Cloud Sync:**
   - Create a Firebase project with **Anonymous Authentication** and **Realtime Database** enabled.
   - Deploy `database.rules.json` to your Firebase Realtime Database.
   - Place your `google-services.json` inside `app/google-services.json` (the app also builds and runs offline without it).

4. **Build a Debug APK:**
   ```bash
   gradle assembleDebug
   ```

5. **Build a Signed Release APK:**
   Place your keystore at `app/zenflip-release.jks` and export the required environment variables:
   ```bash
   export KEYSTORE_PASSWORD="your_keystore_password"
   export KEY_ALIAS="your_key_alias"
   export KEY_PASSWORD="your_key_password"
   # Optional: inject your UPI ID at build time without committing it to git
   export DEVELOPER_UPI_ID="yourid@upi"
   gradle assembleRelease
   ```

---

## Support, Links & Contributing

- **Repository:** [github.com/rudra94225/Zenflip](https://github.com/rudra94225/Zenflip)
- **Releases:** [github.com/rudra94225/Zenflip/releases](https://github.com/rudra94225/Zenflip/releases)
- **Developer GitHub:** [github.com/rudra94225](https://github.com/rudra94225)
- **Instagram:** [@dev_rudra94225](https://www.instagram.com/dev_rudra94225/)
- **Bug Reports:** [Open an Issue](https://github.com/rudra94225/Zenflip/issues) or email [rudradev94225@gmail.com](mailto:rudradev94225@gmail.com)
- **Support the Developer:** ZenFlip is built independently with zero ads or trackers. Voluntary UPI support (`₹10 – ₹100`) is available inside the **Study** tab.

---

## License

This project is licensed under the **MIT License** — see the [LICENSE](LICENSE) file for details.
