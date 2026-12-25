package org.gudu0.countingbot;

import org.gudu0.countingbot.counting.StateStore;
import org.gudu0.countingbot.logging.LogService;
import org.gudu0.countingbot.stats.StatsStore;
import org.gudu0.countingbot.stats.UserStats;
import org.gudu0.countingbot.util.ConsoleLog;
import org.gudu0.countingbot.util.JsonStore;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Achievements: the list of them, the rules for unlocking them, and achievements.json.
 * To add one, add a row to {@link #CATALOG}. The /achievements command is in AchievementsListener.
 */
public class Achievements {

    // ----------------------------
    // Catalog
    // ----------------------------

    /** What can cause an achievement to be checked. */
    public enum Trigger { VALID_COUNT, INVALID_COUNT }

    /** Per-user numbers a condition can test. */
    private enum StatKey { BEST_STREAK, POS_COUNTS }

    /** Channel-wide numbers a condition can test. */
    private enum GlobalKey { LAST_NUMBER }

    /**
     * Do not change an id: achievements.json stores unlocks by id, so everyone who has it would lose it.
     * Some users also have decreasing_count_* unlocks from a removed feature. Those stay in the file.
     */
    private static final List<Def> CATALOG = List.of(
        // Count milestones (exact number sent)
        new Def("count_1", "Count to 1", "Counted 1 for the first time.",
                EnumSet.of(Trigger.VALID_COUNT),
                globalEquals(GlobalKey.LAST_NUMBER, 1)
        ),

        new Def("count_10", "Count to 10", "Successfully counted to 10.",
                EnumSet.of(Trigger.VALID_COUNT),
                globalEquals(GlobalKey.LAST_NUMBER, 10)
        ),

        new Def("count_100", "Count to 100", "Successfully counted to 100.",
                EnumSet.of(Trigger.VALID_COUNT),
                globalEquals(GlobalKey.LAST_NUMBER, 100)
        ),

        new Def("count_1000", "Count to 1000", "Successfully counted to 1000.",
                EnumSet.of(Trigger.VALID_COUNT),
                globalEquals(GlobalKey.LAST_NUMBER, 1000)
        ),

        new Def("count_10000", "Count to 10,000", "Successfully counted to 10,000.",
                EnumSet.of(Trigger.VALID_COUNT),
                globalEquals(GlobalKey.LAST_NUMBER, 10_000)
        ),

        // Personal streak milestones
        new Def("streak_10", "10 Streak", "Reached a streak of 10 without failing.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.BEST_STREAK, 10)
        ),

        new Def("streak_50", "50 Streak", "Reached a streak of 50 without failing.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.BEST_STREAK, 50)
        ),

        new Def("streak_100", "100 Streak", "Reached a streak of 100 without failing.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.BEST_STREAK, 100)
        ),

        new Def("streak_500", "500 Streak", "Reached a streak of 500 without failing.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.BEST_STREAK, 500)
        ),

        new Def("streak_1000", "1000 Streak", "Reached a streak of 1000 without failing.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.BEST_STREAK, 1000)
        ),

        // “Increasing counter” == total valid counts sent (posCounts)
        new Def("increasing_count_1", "Increasing Counter 1", "Sent 1 increasing numbers in the count.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.POS_COUNTS, 1)
        ),

        new Def("increasing_count_10", "Increasing Counter 10", "Sent 10 increasing numbers in the count.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.POS_COUNTS, 10)
        ),

        new Def("increasing_count_100", "Increasing Counter 100", "Sent 100 increasing numbers in the count.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.POS_COUNTS, 100)
        ),

        new Def("increasing_count_1000", "Increasing Counter 1000", "Sent 1000 increasing numbers in the count.",
                EnumSet.of(Trigger.VALID_COUNT),
                userStatAtLeast(StatKey.POS_COUNTS, 1000)
        ),

        // Manual-only (unlocked from CountingListener via unlockById)
        new Def("cause_fail", "Saboteur", "Another user repeated a number you sent, causing them to incorrectly count.",
                EnumSet.noneOf(Trigger.class),
                never()
        ),

        new Def("goal_winner", "Goal Winner", "Was the final counter when a goal was reached.",
                EnumSet.noneOf(Trigger.class),
                never()
        )
    );

    public record Def(String id, String title, String description, EnumSet<Trigger> triggers, Condition condition) {}

    // ----------------------------
    // Conditions
    // ----------------------------

    public interface Condition {
        boolean matches(Context ctx);
    }

    /** The numbers conditions look at, copied once per trigger. */
    public record Context(long lastNumber, long bestStreak, long posCounts) {}

    private static Condition userStatAtLeast(StatKey key, long value) {
        return ctx -> switch (key) {
            case BEST_STREAK -> ctx.bestStreak();
            case POS_COUNTS -> ctx.posCounts();
        } >= value;
    }

    private static Condition globalEquals(@SuppressWarnings("SameParameterValue") GlobalKey key, long value) {
        return ctx -> switch (key) {
            case LAST_NUMBER -> ctx.lastNumber();
        } == value;
    }

    /** For achievements that are only unlocked by {@link #unlockById}. */
    private static Condition never() {
        return ctx -> false;
    }

    // ----------------------------
    // Unlocking
    // ----------------------------

    public enum GrantResult { GRANTED, ALREADY_UNLOCKED, UNKNOWN_ACHIEVEMENT_ID }

    private final JsonStore<State> store;
    private final StateStore stateStore;
    private final StatsStore statsStore;
    private final LogService logs;

    public Achievements(Path path, StateStore stateStore, StatsStore statsStore, LogService logs) {
        this.store = new JsonStore<>(path, State.class, State::new, "achievements.json");
        this.stateStore = stateStore;
        this.statsStore = statsStore;
        this.logs = logs;
        store.startAutoFlush(10);
    }

    public static List<Def> catalog() {
        return CATALOG;
    }

    /** The achievement with this id, or null. */
    public static Def find(String id) {
        for (Def def : CATALOG) {
            if (def.id().equals(id)) return def;
        }
        return null;
    }

    public UserAchievements userAchievements(long userId) {
        synchronized (store.lock) {
            return store.get().getOrCreate(userId);
        }
    }

    /** Unlocks everything for this trigger whose condition the user now meets. */
    public void onTrigger(Trigger trigger, long userId) {
        long now = System.currentTimeMillis();

        // Copy the numbers under their own locks (short + safe)
        long lastNumber;
        synchronized (stateStore.lock) {
            lastNumber = stateStore.state().lastNumber;
        }
        Context ctx;
        synchronized (statsStore.lock) {
            UserStats u = statsStore.data().getOrCreate(userId);
            ctx = new Context(lastNumber, u.bestStreak, u.posCounts);
        }

        synchronized (store.lock) {
            UserAchievements ua = store.get().getOrCreate(userId);

            for (Def def : CATALOG) {
                if (!def.triggers().contains(trigger)) continue;
                if (ua.isUnlocked(def.id())) continue;
                if (!def.condition().matches(ctx)) continue;

                unlock(ua, def, userId, now);
                ConsoleLog.info("Achievements", "Unlocked id=" + def.id() + " title=\"" + def.title() + "\" userId=" + userId);
            }
        }
    }

    public void unlockById(long userId, String achievementId) {
        unlockById(userId, achievementId, null);
    }

    /** Unlocks one achievement directly. For an admin grant, also records which admin did it. */
    public GrantResult unlockById(long userId, String achievementId, Long grantedByAdminUserId) {
        Def def = find(achievementId);
        if (def == null) return GrantResult.UNKNOWN_ACHIEVEMENT_ID;

        synchronized (store.lock) {
            UserAchievements ua = store.get().getOrCreate(userId);
            if (ua.isUnlocked(def.id())) return GrantResult.ALREADY_UNLOCKED;

            if (grantedByAdminUserId != null) {
                ua.grantedByAdminUserId.put(def.id(), grantedByAdminUserId);
            }
            unlock(ua, def, userId, System.currentTimeMillis());
        }
        return GrantResult.GRANTED;
    }

    /** Call while holding store.lock. */
    private void unlock(UserAchievements ua, Def def, long userId, long now) {
        ua.unlockedAtMillis.put(def.id(), now);
        store.markDirty();
        // No mention ping in logs; keep it plain.
        logs.log("Achievement unlocked: " + def.title() + ", by <@" + userId + ">!");
    }

    // ----------------------------
    // achievements.json. Do not rename fields.
    // ----------------------------

    public static final class State {
        @SuppressWarnings("CanBeFinal")
        public Map<Long, UserAchievements> users = new HashMap<>();

        UserAchievements getOrCreate(long userId) {
            return users.computeIfAbsent(userId, k -> new UserAchievements());
        }
    }

    public static final class UserAchievements {
        /** Achievement id -> when it was unlocked. */
        @SuppressWarnings("CanBeFinal")
        public Map<String, Long> unlockedAtMillis = new HashMap<>();

        /** Achievement id -> the admin who granted it. Only for unlocks from /achievements grant. */
        @SuppressWarnings("CanBeFinal")
        public Map<String, Long> grantedByAdminUserId = new HashMap<>();

        boolean isUnlocked(String id) {
            return unlockedAtMillis.containsKey(id);
        }
    }
}
