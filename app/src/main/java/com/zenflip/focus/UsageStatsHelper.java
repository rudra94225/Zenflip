package com.zenflip.focus;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Build;
import android.os.Process;

import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class UsageStatsHelper {

    public static boolean hasUsageStatsPermission(Context context) {
        AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) return false;
        int mode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), context.getPackageName());
        } else {
            mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), context.getPackageName());
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    public static Map<String, Long> getTodayUsageMillisMap(Context context) {
        Map<String, Long> totals = new HashMap<>();
        if (!hasUsageStatsPermission(context)) return totals;

        UsageStatsManager usm = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return totals;

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long startOfDay = cal.getTimeInMillis();
        long now = System.currentTimeMillis();

        UsageEvents events = usm.queryEvents(startOfDay, now);
        if (events != null) {
            Map<String, Long> activeStart = new HashMap<>();
            UsageEvents.Event ev = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(ev);
                String pkg = ev.getPackageName();
                if (pkg == null) continue;
                int type = ev.getEventType();
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND || type == UsageEvents.Event.ACTIVITY_RESUMED) {
                    activeStart.put(pkg, ev.getTimeStamp());
                } else if (type == UsageEvents.Event.MOVE_TO_BACKGROUND || type == UsageEvents.Event.ACTIVITY_PAUSED) {
                    Long started = activeStart.remove(pkg);
                    if (started != null && ev.getTimeStamp() > started) {
                        long prev = totals.containsKey(pkg) ? totals.get(pkg) : 0L;
                        totals.put(pkg, prev + (ev.getTimeStamp() - started));
                    }
                }
            }
            for (Map.Entry<String, Long> entry : activeStart.entrySet()) {
                long started = entry.getValue();
                if (now > started) {
                    long prev = totals.containsKey(entry.getKey()) ? totals.get(entry.getKey()) : 0L;
                    totals.put(entry.getKey(), prev + (now - started));
                }
            }
        }

        if (totals.isEmpty()) {
            List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, now);
            if (stats != null) {
                for (UsageStats st : stats) {
                    if (st.getTotalTimeInForeground() > 0) {
                        long prev = totals.containsKey(st.getPackageName()) ? totals.get(st.getPackageName()) : 0L;
                        totals.put(st.getPackageName(), prev + st.getTotalTimeInForeground());
                    }
                }
            }
        }
        return totals;
    }

    public static long getTodayUsageMillis(Context context, String packageName) {
        Long val = getTodayUsageMillisMap(context).get(packageName);
        return val == null ? 0L : val;
    }

    public static String formatDurationShort(long millis) {
        long totalMins = millis / 60000L;
        if (totalMins <= 0) return "0m";
        long h = totalMins / 60L;
        long m = totalMins % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%dh %dm", h, m);
        }
        return String.format(Locale.US, "%dm", m);
    }

    public static String formatSecondsCompact(long totalSeconds) {
        long clamped = Math.max(0L, totalSeconds);
        if (clamped == 0L) return "0m";
        if (clamped < 60L) {
            return String.format(Locale.US, "%ds", clamped);
        }
        long h = clamped / 3600L;
        long m = (clamped % 3600L) / 60L;
        long s = clamped % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%dh %02dm", h, m);
        }
        if (s > 0 && m < 10) {
            return String.format(Locale.US, "%dm %02ds", m, s);
        }
        return String.format(Locale.US, "%dm", m);
    }
}
