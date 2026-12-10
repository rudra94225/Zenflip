package com.zenflip.focus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import androidx.core.app.NotificationCompat;

import java.util.Locale;

public class FocusTimerService extends Service {

    public static final String ACTION_START = "com.zenflip.focus.ACTION_START";
    public static final String ACTION_PAUSE = "com.zenflip.focus.ACTION_PAUSE";
    public static final String ACTION_RESET = "com.zenflip.focus.ACTION_RESET";
    public static final String ACTION_START_AUTO_YT = "com.zenflip.focus.ACTION_START_AUTO_YT";
    public static final String ACTION_STOP_AUTO_YT = "com.zenflip.focus.ACTION_STOP_AUTO_YT";
    public static final String BROADCAST_TICK = "com.zenflip.focus.BROADCAST_TICK";

    private static final String CHANNEL_ID = "zenflip_timer_channel";
    private static final int NOTIFICATION_ID = 101;
    private static final long SYNC_INTERVAL_SECONDS = 60L; // Periodic 60-second cloud delta sync

    private PrefsManager prefs;
    private ChallengersRepository challengersRepo;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isRunning = false;
    private boolean isAutoSession = false;
    private long lastTickElapsedMs = 0L;
    private long autoSessionSeconds = 0L;
    private String autoVideoLabel = "";
    private long secondsSinceLastCloudSync = 0L;

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && isRunning && isAutoSession) {
                stopAutoSessionCompletely();
            }
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isRunning) return;

            long deltaSec = consumeWallClockDeltaSeconds();
            if (deltaSec > 0L) {
                prefs.incrementTodayStudySeconds(deltaSec);
                if (isAutoSession) {
                    prefs.incrementAutoYtTodaySeconds(deltaSec);
                    autoSessionSeconds += deltaSec;
                }

                secondsSinceLastCloudSync += deltaSec;
                if (secondsSinceLastCloudSync >= SYNC_INTERVAL_SECONDS) {
                    secondsSinceLastCloudSync = 0L;
                    challengersRepo.syncLocalUserStatus(true);
                }

                if (isAutoSession) {
                    updateNotification(autoSessionSeconds);
                    broadcastTick(prefs.getCurrentSeconds(), true);
                } else {
                    long seconds = prefs.getCurrentSeconds();
                    if (prefs.isTimerMode()) {
                        long next = Math.max(0L, seconds - deltaSec);
                        prefs.setCurrentSeconds(next);
                        updateNotification(next);
                        broadcastTick(next, next > 0L);
                        if (next == 0L) {
                            stopManualSession();
                            return;
                        }
                    } else {
                        long next = seconds + deltaSec;
                        prefs.setCurrentSeconds(next);
                        updateNotification(next);
                        broadcastTick(next, true);
                    }
                }
            }

            handler.postDelayed(this, 1000L);
        }
    };

    private long consumeWallClockDeltaSeconds() {
        long nowMs = SystemClock.elapsedRealtime();
        if (lastTickElapsedMs <= 0L) {
            lastTickElapsedMs = nowMs;
            return 0L;
        }
        long elapsedMs = nowMs - lastTickElapsedMs;
        if (elapsedMs < 1000L) {
            return 0L;
        }
        long deltaSec = elapsedMs / 1000L;
        // Guard against impossible jumps (e.g., deep sleep anomaly)
        deltaSec = Math.min(deltaSec, 300L);
        lastTickElapsedMs += deltaSec * 1000L;
        return deltaSec;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new PrefsManager(this);
        challengersRepo = new ChallengersRepository(this);
        createNotificationChannel();
        registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_START.equals(action)) {
            startManualSession();
        } else if (ACTION_PAUSE.equals(action)) {
            pauseManualSession();
        } else if (ACTION_RESET.equals(action)) {
            resetManualSession();
        } else if (ACTION_START_AUTO_YT.equals(action)) {
            String videoTitle = intent.getStringExtra("video_title");
            String videoSub = intent.getStringExtra("video_subtitle");
            startOrUpdateAutoSession(videoTitle, videoSub);
        } else if (ACTION_STOP_AUTO_YT.equals(action)) {
            stopAutoSessionCompletely();
        }
        return START_STICKY;
    }

    private void startManualSession() {
        // Flush any in-flight auto-focus time cleanly before switching to manual session
        if (isRunning && isAutoSession) {
            flushRemainingAutoSeconds();
        }
        isAutoSession = false;
        prefs.setAutoFocusActive(false);
        prefs.setAutoFocusVideoTitle("");
        prefs.setManualSessionRunning(true);

        if (prefs.isTimerMode() && prefs.getCurrentSeconds() <= 0) {
            prefs.setCurrentSeconds(prefs.getTimerPresetSeconds());
        }
        isRunning = true;
        lastTickElapsedMs = SystemClock.elapsedRealtime();
        secondsSinceLastCloudSync = 0L;
        prefs.setSessionRunning(true);
        challengersRepo.syncLocalUserStatus(true);

        promoteForeground(prefs.getCurrentSeconds());

        handler.removeCallbacks(tickRunnable);
        broadcastTick(prefs.getCurrentSeconds(), true);
        handler.postDelayed(tickRunnable, 1000L);
    }

    private void startOrUpdateAutoSession(String videoTitle, String videoSub) {
        String cleanTitle = videoTitle == null ? "" : videoTitle.trim();
        if (cleanTitle.length() > 48) {
            cleanTitle = cleanTitle.substring(0, 48) + "...";
        }
        autoVideoLabel = cleanTitle.isEmpty()
                ? (videoSub != null && !videoSub.isEmpty() ? videoSub : "Educational YouTube Video")
                : cleanTitle;
        prefs.setAutoFocusVideoTitle(autoVideoLabel);

        // If user manually started a timer/counter, keep their manual session untouched
        if (isRunning && !isAutoSession) {
            prefs.setAutoFocusActive(true);
            updateNotification(prefs.getCurrentSeconds());
            return;
        }

        // Already running Auto-Focus and user switched to another EDU video: flush delta & update title
        if (isRunning && isAutoSession) {
            flushRemainingAutoSeconds();
            updateNotification(autoSessionSeconds);
            broadcastTick(prefs.getCurrentSeconds(), true);
            return;
        }

        // Start background Auto-Focus session automatically!
        isAutoSession = true;
        isRunning = true;
        lastTickElapsedMs = SystemClock.elapsedRealtime();
        autoSessionSeconds = prefs.getAutoYtTodaySeconds();
        secondsSinceLastCloudSync = 0L;
        prefs.setAutoFocusActive(true);
        prefs.setManualSessionRunning(false);
        prefs.setSessionRunning(true);
        challengersRepo.syncLocalUserStatus(true);

        promoteForeground(autoSessionSeconds);

        handler.removeCallbacks(tickRunnable);
        broadcastTick(prefs.getCurrentSeconds(), true);
        handler.postDelayed(tickRunnable, 1000L);
    }

    private void flushRemainingAutoSeconds() {
        long delta = consumeWallClockDeltaSeconds();
        if (delta > 0L) {
            prefs.incrementTodayStudySeconds(delta);
            prefs.incrementAutoYtTodaySeconds(delta);
            autoSessionSeconds += delta;
        }
    }

    /**
     * Turns automatic background Focus Mode COMPLETELY OFF when leaving YouTube
     * and guarantees every elapsed second is permanently added to today's total focus time & rank.
     */
    private void stopAutoSessionCompletely() {
        if (isRunning && isAutoSession) {
            flushRemainingAutoSeconds();
        }
        prefs.setAutoFocusActive(false);
        prefs.setAutoFocusVideoTitle("");

        // Never kill a timer the user manually started
        if (!isAutoSession) {
            if (isRunning) {
                updateNotification(prefs.getCurrentSeconds());
            }
            return;
        }

        isAutoSession = false;
        isRunning = false;
        lastTickElapsedMs = 0L;
        autoSessionSeconds = 0L;
        prefs.setSessionRunning(false);
        prefs.setManualSessionRunning(false);

        // Immediately sync updated todayStudySeconds so Challengers rank reflects exact total
        challengersRepo.syncLocalUserStatus(false);

        handler.removeCallbacks(tickRunnable);
        broadcastTick(prefs.getCurrentSeconds(), false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void pauseManualSession() {
        if (isRunning) {
            long delta = consumeWallClockDeltaSeconds();
            if (delta > 0L) {
                prefs.incrementTodayStudySeconds(delta);
                if (isAutoSession) prefs.incrementAutoYtTodaySeconds(delta);
            }
        }
        isRunning = false;
        isAutoSession = false;
        lastTickElapsedMs = 0L;
        prefs.setSessionRunning(false);
        prefs.setManualSessionRunning(false);
        prefs.setAutoFocusActive(false);
        prefs.setAutoFocusVideoTitle("");
        challengersRepo.syncLocalUserStatus(false);
        handler.removeCallbacks(tickRunnable);
        broadcastTick(prefs.getCurrentSeconds(), false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void resetManualSession() {
        isRunning = false;
        isAutoSession = false;
        lastTickElapsedMs = 0L;
        prefs.setSessionRunning(false);
        prefs.setManualSessionRunning(false);
        prefs.setAutoFocusActive(false);
        prefs.setAutoFocusVideoTitle("");
        challengersRepo.syncLocalUserStatus(false);
        handler.removeCallbacks(tickRunnable);
        long resetVal = prefs.isTimerMode() ? prefs.getTimerPresetSeconds() : 0L;
        prefs.setCurrentSeconds(resetVal);
        broadcastTick(resetVal, false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void stopManualSession() {
        isRunning = false;
        isAutoSession = false;
        lastTickElapsedMs = 0L;
        prefs.setSessionRunning(false);
        prefs.setManualSessionRunning(false);
        prefs.setAutoFocusActive(false);
        prefs.setAutoFocusVideoTitle("");
        challengersRepo.syncLocalUserStatus(false);
        handler.removeCallbacks(tickRunnable);
        broadcastTick(0L, false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void promoteForeground(long displaySeconds) {
        Notification notif = buildNotification(displaySeconds);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notif);
        }
    }

    private void broadcastTick(long seconds, boolean running) {
        Intent i = new Intent(BROADCAST_TICK);
        i.setPackage(getPackageName());
        i.putExtra("seconds", seconds);
        i.putExtra("running", running);
        i.putExtra("auto_focus", isAutoSession);
        i.putExtra("auto_seconds", autoSessionSeconds);
        sendBroadcast(i);
    }

    private Notification buildNotification(long totalSeconds) {
        long h = totalSeconds / 3600L;
        long m = (totalSeconds % 3600L) / 60L;
        long s = totalSeconds % 60L;
        String timeStr = String.format(Locale.US, "%02d:%02d:%02d", h, m, s);

        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        String title;
        String contentText;
        if (isAutoSession) {
            title = "Auto-Focus (YT Study)  •  " + timeStr;
            contentText = autoVideoLabel.isEmpty()
                    ? "Counting educational YouTube focus time"
                    : "Studying: " + autoVideoLabel;
        } else {
            String modeLabel = prefs.isTimerMode() ? "Focus Timer" : "Focus Counter";
            title = modeLabel + "  •  " + timeStr;
            contentText = prefs.isAutoFocusActive() && !autoVideoLabel.isEmpty()
                    ? "Studying: " + autoVideoLabel
                    : "ZenFlip AMOLED shield active";
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_zen)
                .setContentTitle(title)
                .setContentText(contentText)
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(pi)
                .build();
    }

    private void updateNotification(long totalSeconds) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(totalSeconds));
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "ZenFlip Focus Session",
                    NotificationManager.IMPORTANCE_LOW
            );
            ch.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override
    public void onDestroy() {
        if (isRunning && isAutoSession) {
            flushRemainingAutoSeconds();
        }
        handler.removeCallbacks(tickRunnable);
        try {
            unregisterReceiver(screenOffReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
