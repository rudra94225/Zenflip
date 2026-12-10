package com.zenflip.focus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Random;
import java.util.TimeZone;

/**
 * 100% Offline Humanized Challengers Engine.
 * Manages 9 realistic study bots persisted daily at IST midnight:
 * - 2 Night Clutchers (low daytime, steady climb 6:00 PM -> 12:00 AM-1:30 AM)
 * - 1 Midnight / Late-Night Grinder (starts ~12:00 AM, runs to randomized 4:00 AM-6:00 AM)
 * - 6 Unpredictable Daytime bots (strictly 6:30 AM-9:00 PM with high daily variance)
 *
 * Uses randomized study blocks (25-75m) with organic micro-breaks (10-40m) and tiny
 * sub-minute pauses so live focus counters tick naturally and NEVER reset or jump on reopen.
 */
public class BotChallengerEngine {

    private static final int ARCH_NIGHT_CLUTCHER = 1;
    private static final int ARCH_MIDNIGHT_GRINDER = 2;
    private static final int ARCH_DAYTIME = 3;

    private static class BotSpec {
        final String id;
        final String profileId;
        final String name;
        final String exam;
        final int archetype;

        BotSpec(String id, String profileId, String name, String exam, int archetype) {
            this.id = id;
            this.profileId = profileId;
            this.name = name;
            this.exam = exam;
            this.archetype = archetype;
        }
    }

    private static class FocusSegment {
        final int startSec;
        final int endSec;

        FocusSegment(int startSec, int endSec) {
            this.startSec = startSec;
            this.endSec = endSec;
        }
    }

    private static class BotDailyPlan {
        final BotSpec spec;
        final List<FocusSegment> segments;

        BotDailyPlan(BotSpec spec, List<FocusSegment> segments) {
            this.spec = spec;
            this.segments = segments;
        }
    }

    private static final BotSpec[] BOT_SPECS = new BotSpec[]{
            // 2 Night Clutchers
            new BotSpec("bot_nc_1", "ZF-NC01", "Aarav_M", "JEE", ARCH_NIGHT_CLUTCHER),
            new BotSpec("bot_nc_2", "ZF-NC02", "Nisha.K", "Boards", ARCH_NIGHT_CLUTCHER),
            // 1 Midnight / Late-Night Grinder
            new BotSpec("bot_mg_1", "ZF-MG01", "Rohan_00", "UPSC", ARCH_MIDNIGHT_GRINDER),
            // 6 Unpredictable Daytime Bots
            new BotSpec("bot_dt_1", "ZF-DT01", "Ananya_S", "Boards", ARCH_DAYTIME),
            new BotSpec("bot_dt_2", "ZF-DT02", "Kabir.dev", "Coding", ARCH_DAYTIME),
            new BotSpec("bot_dt_3", "ZF-DT03", "Meera_Bio", "NEET", ARCH_DAYTIME),
            new BotSpec("bot_dt_4", "ZF-DT04", "Devansh", "JEE", ARCH_DAYTIME),
            new BotSpec("bot_dt_5", "ZF-DT05", "Priya_CA", "CA", ARCH_DAYTIME),
            new BotSpec("bot_dt_6", "ZF-DT06", "Siddharth", "GATE", ARCH_DAYTIME)
    };

    /**
     * Returns true if the candidate display name collides (case-insensitive / canonical key)
     * with any of ZenFlip's built-in Challengers bots.
     */
    public static boolean isReservedBotUsername(String candidateDisplayName) {
        String candKey = AccountIdentity.normalizeUsernameKey(candidateDisplayName);
        if (candKey.isEmpty()) return false;
        for (BotSpec spec : BOT_SPECS) {
            String botKey = AccountIdentity.normalizeUsernameKey(spec.name);
            if (candKey.equals(botKey)) {
                return true;
            }
        }
        return false;
    }

    private final PrefsManager prefs;
    private String loadedDateKey = "";
    private final List<BotDailyPlan> cachedPlans = new ArrayList<>();

    public BotChallengerEngine(PrefsManager prefs) {
        this.prefs = prefs;
    }

    public List<ChallengerEntry> getBotsSnapshot(long nowEpochSeconds) {
        String todayKey = PrefsManager.getTodayIstKey();
        ensurePlansLoaded(todayKey);

        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"));
        cal.setTimeInMillis(nowEpochSeconds * 1000L);
        int secOfDay = cal.get(Calendar.HOUR_OF_DAY) * 3600
                + cal.get(Calendar.MINUTE) * 60
                + cal.get(Calendar.SECOND);

        List<ChallengerEntry> out = new ArrayList<>(cachedPlans.size());
        for (BotDailyPlan plan : cachedPlans) {
            long accumulated = 0L;
            boolean liveNow = false;

            for (FocusSegment seg : plan.segments) {
                if (secOfDay >= seg.endSec) {
                    accumulated += (seg.endSec - seg.startSec);
                } else if (secOfDay >= seg.startSec) {
                    accumulated += (secOfDay - seg.startSec);
                    liveNow = true;
                    break;
                } else {
                    break;
                }
            }

            out.add(new ChallengerEntry(
                    plan.spec.id,
                    plan.spec.profileId,
                    plan.spec.name,
                    plan.spec.exam,
                    "bot",
                    accumulated,
                    liveNow,
                    nowEpochSeconds,
                    false,
                    true
            ));
        }
        return out;
    }

    private synchronized void ensurePlansLoaded(String todayKey) {
        if (todayKey.equals(loadedDateKey) && !cachedPlans.isEmpty()) {
            return;
        }
        cachedPlans.clear();

        String savedJson = prefs.getBotScheduleJsonForDate(todayKey);
        if (savedJson != null && !savedJson.isEmpty()) {
            if (deserializePlans(savedJson)) {
                loadedDateKey = todayKey;
                return;
            }
        }

        // Generate fresh randomized schedules at midnight and persist to SharedPreferences
        long deterministicDaySeed = 0x5A454E464C4950L ^ ((long) todayKey.hashCode() * 1103515245L);
        Random rng = new Random(deterministicDaySeed);
        for (BotSpec spec : BOT_SPECS) {
            List<FocusSegment> segs;
            if (spec.archetype == ARCH_NIGHT_CLUTCHER) {
                segs = buildNightClutcherSchedule(rng);
            } else if (spec.archetype == ARCH_MIDNIGHT_GRINDER) {
                segs = buildMidnightGrinderSchedule(rng);
            } else {
                segs = buildUnpredictableDaytimeSchedule(rng);
            }
            cachedPlans.add(new BotDailyPlan(spec, segs));
        }

        prefs.saveBotScheduleJson(todayKey, serializePlans());
        loadedDateKey = todayKey;
    }

    /**
     * Night Clutcher:
     * - Optional post-midnight finish (00:00 -> 00:40..01:30)
     * - Low daytime presence (only 1-2 short light blocks totaling ~25-55m)
     * - Main evening-to-late-night climb (~18:00 -> 23:55) with 25-75m blocks & 10-35m breaks
     */
    private List<FocusSegment> buildNightClutcherSchedule(Random rng) {
        List<FocusSegment> segs = new ArrayList<>();

        // Post-midnight tail (12:00 AM - 1:30 AM)
        if (rng.nextFloat() < 0.80f) {
            int start = randRange(rng, 2 * 60, 14 * 60);
            int endLimit = randRange(rng, 45 * 60, 90 * 60);
            appendFragmentedSession(segs, start, endLimit, rng);
        }

        // Low daytime activity (between 11:00 AM and 4:30 PM)
        int daySessions = 1 + rng.nextInt(2); // 1 or 2 short sessions
        int cursor = randRange(rng, 11 * 3600, 13 * 3600);
        for (int i = 0; i < daySessions; i++) {
            int dur = randRange(rng, 16 * 60, 28 * 60);
            if (cursor + dur < 16 * 3600 + 45 * 60) {
                appendFragmentedSession(segs, cursor, cursor + dur, rng);
                cursor += dur + randRange(rng, 50 * 60, 110 * 60);
            }
        }

        // Evening climb (~5:50 PM - 6:25 PM through 11:55 PM)
        int eveningCursor = randRange(rng, 17 * 3600 + 50 * 60, 18 * 3600 + 25 * 60);
        int targetEveningTotal = randRange(rng, 170 * 60, 275 * 60); // ~2.8h to 4.6h evening climb
        int eveningAdded = 0;

        while (eveningCursor < 23 * 3600 + 40 * 60 && eveningAdded < targetEveningTotal) {
            int blockDur = randRange(rng, 25 * 60, 72 * 60);
            int remaining = targetEveningTotal - eveningAdded;
            if (blockDur > remaining + 10 * 60) {
                blockDur = Math.max(20 * 60, remaining);
            }
            int blockEnd = Math.min(23 * 3600 + 56 * 60, eveningCursor + blockDur);
            if (blockEnd - eveningCursor >= 15 * 60) {
                appendFragmentedSession(segs, eveningCursor, blockEnd, rng);
                eveningAdded += (blockEnd - eveningCursor);
            }
            eveningCursor = blockEnd + randRange(rng, 10 * 60, 36 * 60);
        }

        return segs;
    }

    /**
     * Midnight / Late-Night Grinder:
     * - Starts accumulating around 12:00 AM (00:00..00:16)
     * - Runs until randomized early-morning stop between 4:00 AM and 6:00 AM
     * - Realistic 28-75m sessions + 10-28m micro-breaks
     */
    private List<FocusSegment> buildMidnightGrinderSchedule(Random rng) {
        List<FocusSegment> segs = new ArrayList<>();
        int cursor = randRange(rng, 60, 16 * 60);
        int stopTime = randRange(rng, 4 * 3600, 6 * 3600); // 4:00 AM - 6:00 AM

        while (cursor + 20 * 60 < stopTime) {
            int blockDur = randRange(rng, 28 * 60, 75 * 60);
            int blockEnd = Math.min(stopTime, cursor + blockDur);
            appendFragmentedSession(segs, cursor, blockEnd, rng);
            cursor = blockEnd + randRange(rng, 10 * 60, 28 * 60);
        }

        // Occasionally does a light afternoon/evening review on 25% of days
        if (rng.nextFloat() < 0.25f) {
            int revStart = randRange(rng, 16 * 3600, 19 * 3600);
            int revDur = randRange(rng, 20 * 60, 42 * 60);
            appendFragmentedSession(segs, revStart, revStart + revDur, rng);
        }

        return segs;
    }

    /**
     * Unpredictable Daytime Bot:
     * - Strictly between 6:30 AM and 8:00 PM - 9:00 PM
     * - High daily variance: Light (25%), Moderate (45%), Heavy (30%)
     * - Organic 25-75m sessions + 10-40m breaks + varied idle gaps
     */
    private List<FocusSegment> buildUnpredictableDaytimeSchedule(Random rng) {
        List<FocusSegment> segs = new ArrayList<>();

        float moodRoll = rng.nextFloat();
        int targetTotalSec;
        if (moodRoll < 0.25f) {
            // Light / low-energy day: 35m - 1h 35m
            targetTotalSec = randRange(rng, 35 * 60, 95 * 60);
        } else if (moodRoll < 0.70f) {
            // Moderate steady day: 2h 10m - 4h 35m
            targetTotalSec = randRange(rng, 130 * 60, 275 * 60);
        } else {
            // Heavy focused day: 4h 40m - 7h 15m (competitive, never impossible)
            targetTotalSec = randRange(rng, 280 * 60, 435 * 60);
        }

        int earliestStart = 6 * 3600 + 30 * 60; // 6:30 AM
        int latestEnd = randRange(rng, 20 * 3600, 21 * 3600); // 8:00 PM - 9:00 PM

        // Randomize wake/first-study time between 6:35 AM and 11:30 AM
        int cursor = randRange(rng, earliestStart + 5 * 60, 11 * 3600 + 30 * 60);
        int accumulated = 0;

        while (cursor + 20 * 60 < latestEnd && accumulated < targetTotalSec) {
            int sessionDur = randRange(rng, 25 * 60, 75 * 60);
            int remaining = targetTotalSec - accumulated;
            if (sessionDur > remaining + 12 * 60) {
                sessionDur = Math.max(18 * 60, remaining);
            }

            int blockEnd = Math.min(latestEnd, cursor + sessionDur);
            if (blockEnd - cursor >= 15 * 60) {
                appendFragmentedSession(segs, cursor, blockEnd, rng);
                accumulated += (blockEnd - cursor);
            }

            // Mix normal micro-breaks (10-40m) with occasional longer lunch/class gaps (45-105m)
            int breakSec = rng.nextFloat() < 0.30f
                    ? randRange(rng, 45 * 60, 105 * 60)
                    : randRange(rng, 10 * 60, 40 * 60);
            cursor = blockEnd + breakSec;
        }

        return segs;
    }

    /**
     * Adds subtle human micro-pauses (e.g. water/stretch pauses of 25-95 seconds inside longer blocks)
     * and non-aligned second boundaries so ticks look organic and strictly monotonic.
     */
    private void appendFragmentedSession(List<FocusSegment> list, int rawStart, int rawEnd, Random rng) {
        int start = Math.max(0, rawStart + rng.nextInt(45));
        int end = Math.min(86390, rawEnd);
        if (end - start < 180) return;

        int cursor = start;
        while (cursor < end) {
            int chunk = randRange(rng, 12 * 60, 26 * 60);
            int chunkEnd = Math.min(end, cursor + chunk);
            if (chunkEnd > cursor) {
                list.add(new FocusSegment(cursor, chunkEnd));
            }
            if (chunkEnd >= end) break;
            // Small organic pause (20-85 seconds) before resuming
            cursor = chunkEnd + randRange(rng, 20, 85);
        }
    }

    private int randRange(Random rng, int minInclusive, int maxInclusive) {
        if (maxInclusive <= minInclusive) return minInclusive;
        return minInclusive + rng.nextInt(maxInclusive - minInclusive + 1);
    }

    private String serializePlans() {
        try {
            JSONObject root = new JSONObject();
            for (BotDailyPlan plan : cachedPlans) {
                JSONArray arr = new JSONArray();
                for (FocusSegment seg : plan.segments) {
                    JSONArray pair = new JSONArray();
                    pair.put(seg.startSec);
                    pair.put(seg.endSec);
                    arr.put(pair);
                }
                root.put(plan.spec.id, arr);
            }
            return root.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean deserializePlans(String json) {
        try {
            JSONObject root = new JSONObject(json);
            List<BotDailyPlan> loaded = new ArrayList<>();
            for (BotSpec spec : BOT_SPECS) {
                JSONArray arr = root.optJSONArray(spec.id);
                if (arr == null) return false;
                List<FocusSegment> segs = new ArrayList<>(arr.length());
                for (int i = 0; i < arr.length(); i++) {
                    JSONArray pair = arr.getJSONArray(i);
                    segs.add(new FocusSegment(pair.getInt(0), pair.getInt(1)));
                }
                loaded.add(new BotDailyPlan(spec, segs));
            }
            cachedPlans.clear();
            cachedPlans.addAll(loaded);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
