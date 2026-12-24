package org.gudu0.countingbot.achievements;

public final class Conditions {
    private Conditions() {}

    public static Condition userStatAtLeast(StatKey key, long value) {
        return new UserStatAtLeast(key, value);
    }

    public static Condition globalEquals(GlobalKey key, long value) {
        return new GlobalEquals(key, value);
    }

    // For “manual-only” achievements (unlocked via code, not via triggers)
    public static Condition never() {
        return ctx -> false;
    }

    private record UserStatAtLeast(StatKey key, long value) implements Condition {
        @Override public boolean matches(AchievementContext ctx) {
            long v = switch (key) {
                case BEST_STREAK -> ctx.stats.bestStreak();
                case POS_COUNTS -> ctx.stats.posCounts();
            };
            return v >= value;
        }
    }

    private record GlobalEquals(GlobalKey key, long value) implements Condition {
        @Override public boolean matches(AchievementContext ctx) {
            long v = switch (key) {
                case LAST_NUMBER -> ctx.counting.lastNumber();
            };
            return v == value;
        }
    }

}
