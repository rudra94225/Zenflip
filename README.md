<div align="center">

<!-- Replace with banner/logo URL -->
<!-- <img src="https://raw.githubusercontent.com/rudra94225/Zenflip/main/assets/banner.png" alt="ZenFlip Banner" width="720" /> -->

# ZenFlip

**Pure AMOLED Flip Clock, On-Device Focus Shield, Offline YouTube Auto-Focus & Live Study Challengers for Android.**

[![Build Signed Release APK](https://github.com/rudra94225/Zenflip/actions/workflows/build-apk.yml/badge.svg)](https://github.com/rudra94225/Zenflip/actions/workflows/build-apk.yml)
[![Latest Release](https://img.shields.io/github/v/release/rudra94225/Zenflip?color=34D399&label=Release)](https://github.com/rudra94225/Zenflip/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-F5F7FA.svg)](LICENSE.md)
[![Language: Java 17](https://img.shields.io/badge/Java-17-FBBF24.svg)](https://openjdk.org/)
[![Platform: Android 8.0+](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-34D399.svg)](https://developer.android.com/)

</div>

---

## Overview

**ZenFlip** is a distraction-free Android study and focus companion built around a pure `#000000` AMOLED aesthetic and Liquid Glass UI. It combines a 3D mechanical flip clock with an on-device Accessibility Focus Shield, an instant offline YouTube educational video classifier, and an offline-first cloud leaderboard for students preparing for competitive and board exams.

### Key Features

#### Flip Clock & Idle Zen Mode
- **3D Mechanical Flip Clock:** Custom `FlipDigitView` with hardware-accelerated flip animations, portrait & landscape layouts, and true `#000000` AMOLED surfaces.
- **Timer & Counter Modes:** Switch between countdown Timer and count-up Counter (Stopwatch) modes using a tactile `WheelPickerView` with low-latency `SoundPool` detent clicks and haptic feedback.
- **2-Second Idle Zen Mode:** Automatically fades UI chrome and scales the clock after 2 seconds of inactivity during active sessions.
- **Persistent Foreground Tracking:** `FocusTimerService` tracks sessions using a monotonic wall clock with a live notification indicator.

#### Focus Shield & App Limits
- **Targeted Short-Form Blocking:** Blocks **YouTube Shorts** and **Instagram Reels** without blocking Instagram DMs, chats, normal feed, or profiles.
- **Full App Blocker & Daily Caps:** Lock distracting apps completely or set custom per-app daily usage limits powered by Android `UsageStatsManager`.
- **Safe Smart Defaults:** `SocialAppDetector` auto-blocks curated distraction apps while explicitly protecting system and utility apps (Dialer, SMS, Contacts, Launchers, Keyboards, Live Transcribe, Settings, etc.).
- **Always Active or Session-Only:** Enforce the shield 24/7 or only while a focus session is running.
- **Instant AMOLED Shield Overlay:** Full-screen `TYPE_APPLICATION_OVERLAY` shield that pauses media playback and requests transient audio focus.

#### 100% Offline YouTube Auto-Focus Engine
- **Zero-API On-Device Classifier:** `OfflineEduClassifier` classifies YouTube videos in `<1ms` with zero network calls, working identically on **online streams and offline downloaded videos**.
- **Automatic Study Tracking:** Starts background Auto-Focus automatically when an educational lecture is detected and commits exact elapsed time to your daily total and rank; stops automatically when you leave YouTube.
- **Non-Educational Video Blocker:** Displays an explanation overlay on non-study videos and cleanly closes the video (including YouTube's internal floating miniplayer) before returning to YouTube Home.
- **Built-In Classifier Tester:** Test any video title offline directly inside the Study tab, or enable live inspector toasts.

#### Offline-First Cloud Challengers & Leaderboard
- **Privacy-First Cloud Sync:** Powered by Firebase Realtime Database and Anonymous Auth. Your email is hashed locally with SHA-256 into a 24-hex `accountKey` and is **never** stored in plaintext or exposed to other users.
- **Globally Unique Usernames:** Enforced via atomic Firebase RTDB transactions (`usernames/{usernameKey}`) with lookalike and bot-name collision protection.
- **Exam Filters & Ghost Mode:** Filter live rankings by `All`, `Boards`, `JEE`, `NEET`, `UPSC`, `GATE`, `CA`, `Med`, `Coding`, or `General`, or enable Ghost Mode to keep cloud backups private.
- **9 Humanized Offline Study Bots:** `BotChallengerEngine` simulates realistic daily schedules (2 Night Clutchers, 1 Midnight Grinder, and 6 Daytime bots) with IST midnight rollover.

#### In-App Auto-Updater & Guided Onboarding
- **Dual-Engine In-App Updater:** Checks GitHub Releases via REST API with a zero-rate-limit GitHub Web fallback (for CGNAT mobile networks), downloads APKs via 4-way parallel Range chunking, verifies APK integrity, and launches in-place `FileProvider` installation.
- **3-Step Onboarding:** Guided Cloud Save setup, interactive Permissions Hub, and a 6-step Spotlight Tutorial.

---

## Screenshots / Demo

| Flip Clock (Portrait & Zen Mode) | Focus Shield & App Limits | Offline YouTube Auto-Focus | Live Challengers Rank |
| :---: | :---: | :---: | :---: |
| ![Clock Placeholder](https://via.placeholder.com/240x480/000000/FFFFFF?text=Flip+Clock) | ![Shield Placeholder](https://via.placeholder.com/240x480/000000/FFFFFF?text=Focus+Shield) | ![Study Placeholder](https://via.placeholder.com/240x480/000000/FFFFFF?text=YouTube+Study) | ![Rank Placeholder](https://via.placeholder.com/240x480/000000/FFFFFF?text=Challengers+Rank) |

<!-- Replace the placeholder URLs above with your actual app screenshots or GIFs -->

---

## Tech Stack & Architecture

- **Language:** Java 17
- **Build System:** Gradle 8.7, Android Gradle Plugin (AGP) `8.5.2`
- **Android SDK:** `minSdk 26` (Android 8.0) | `compileSdk 34` | `targetSdk 34` (Android 14)
- **UI & Motion:** AndroidX AppCompat (`1.7.0`), Material Components (`1.12.0`), ConstraintLayout (`2.1.4`), RecyclerView (`1.3.2`), DynamicAnimation Spring Physics (`1.0.0`), Lifecycle ViewModel/LiveData (`2.8.6`), Android 12+ `RenderEffect` backdrop blur
- **System APIs:** `AccessibilityService`, `UsageStatsManager`, `WindowManager` (`SYSTEM_ALERT_WINDOW`), `ForegroundService` (`specialUse`), `FileProvider`, `SoundPool`
- **Cloud Backend (Optional):** Firebase BoM (`33.5.1`) — `firebase-auth` (Anonymous Auth) & `firebase-database` (Realtime Database with offline persistence and `database.rules.json`)

### Project Structure

```text
ZenFlip/
├── .github/workflows/
│   ├── build-apk.yml              # CI/CD: Builds signed release APK & publishes GitHub Release
│   └── bundle.yml                 # Manual workflow to bundle codebase into a single text file
├── app/
│   ├── build.gradle               # App config (com.zenflip.focus, v5.2.0, signing, Firebase)
│   ├── proguard-rules.pro         # ProGuard keep rules for ChallengerEntry
│   └── src/main/
│       ├── AndroidManifest.xml    # Permissions, Activities, Accessibility & Foreground Services
│       ├── java/com/zenflip/focus/
│       │   ├── MainActivity.java              # 4-tab host (Clock, Shield, Study, Rank)
│       │   ├── FlipDigitView.java             # Custom 3D mechanical flip clock view
│       │   ├── WheelPickerView.java           # Tactile mechanical time dial with SoundPool
│       │   ├── FocusTimerService.java         # Foreground timer & YouTube Auto-Focus service
│       │   ├── FocusAccessibilityService.java # App blocker, Shorts/Reels & YT monitor
│       │   ├── YouTubeChannelInspector.java   # Online & offline YouTube UI metadata extractor
│       │   ├── OfflineEduClassifier.java      # On-device <1ms educational video classifier
│       │   ├── ShieldOverlayManager.java      # Full-screen AMOLED overlay & media pause
│       │   ├── SocialAppDetector.java         # Safe social defaults & system app protection
│       │   ├── CloudSyncManager.java          # Offline-first Firebase RTDB sync engine
│       │   ├── BotChallengerEngine.java       # 9 humanized offline study bots (IST rollover)
│       │   ├── AccountIdentity.java           # SHA-256 accountKey & username validation
│       │   ├── AppUpdateManager.java          # Parallel-chunked GitHub Releases auto-updater
│       │   └── ...                            # Dialogs, ViewModel, PrefsManager, ZenMotion
│       └── res/                   # Layouts (portrait & landscape), drawables, themes, XML configs
├── database.rules.json            # Firebase Realtime Database security & validation rules
├── build.gradle                   # Root Gradle plugins
├── settings.gradle                # Project & repository configuration
└── gradle.properties              # JVM & AndroidX build flags
```

---

## Installation & Usage

### For End Users
1. Download the latest signed APK from [**GitHub Releases**](https://github.com/rudra94225/Zenflip/releases/latest).
2. Install the APK on your Android 8.0+ device (allow *Install unknown apps* if prompted).
3. Complete the 3-step in-app onboarding:
   - Link a private email and pick a unique username.
   - Enable **Focus Shield Engine** (Accessibility) and **Instant Shield Overlay** (Draw over other apps) for full blocking and YouTube Auto-Focus.
   - Optionally grant **Usage Access** (for per-app daily limits) and **Unrestricted Battery**.
4. Future updates can be downloaded and installed directly inside the app via **Study → Check for Updates** (or **Rank → MY ID → Check for Updates**).

### For Developers (Build from Source)

1. **Clone the repository:**
   ```bash
   git clone https://github.com/rudra94225/Zenflip.git
   cd Zenflip
   ```

2. **Optional — Configure Firebase Cloud Sync:**
   - Create a Firebase project with **Anonymous Authentication** and **Realtime Database** enabled.
   - Deploy `database.rules.json` to your Firebase Realtime Database.
   - Place your `google-services.json` inside `app/google-services.json` (the app also builds and runs offline without it, and supports runtime Firebase URL/API Key configuration via **Rank → MY ID → Cloud Sync**).

3. **Build a Debug APK:**
   ```bash
   ./gradlew assembleDebug
   ```
   *(If you do not have the Gradle wrapper locally, use Gradle 8.7 with JDK 17: `gradle assembleDebug`.)*

4. **Build a Signed Release APK:**
   Place your keystore at `app/zenflip-release.jks` and export the required environment variables:
   ```bash
   export KEYSTORE_PASSWORD="your_keystore_password"
   export KEY_ALIAS="your_key_alias"
   gradle assembleRelease
   ```

---

## Support, Links & Contributing

- **Repository:** [github.com/rudra94225/Zenflip](https://github.com/rudra94225/Zenflip)
- **Releases:** [github.com/rudra94225/Zenflip/releases](https://github.com/rudra94225/Zenflip/releases)
- **Bug Reports & Feature Requests:** [Open an Issue](https://github.com/rudra94225/Zenflip/issues)
- **Developer Contact / Socials:** `[Add your Twitter/X, LinkedIn, or Email link here]`
- **Support the Developer:** ZenFlip is built independently with zero ads or trackers. Voluntary UPI support (`₹10 – ₹100`) is available directly inside the app.

Contributions, bug reports, and pull requests are welcome! Please open an issue first to discuss major changes.

---

## License

This project is licensed under the **MIT License** — see the [LICENSE.md](LICENSE.md) file for details.