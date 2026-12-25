package org.gudu0.countingbot;

import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.util.ConsoleLog;
import org.gudu0.countingbot.util.JsonStore;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToLongFunction;

/** /stats and /leaderboard, and what is saved in stats.json. */
public class StatsListener extends ListenerAdapter implements CommandGuards {
    private final JsonStore<State> stats;
    private final JsonStore<CountingListener.State> counting;

    public StatsListener(JsonStore<State> stats, JsonStore<CountingListener.State> counting) {
        this.stats = stats;
        this.counting = counting;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case "stats" -> handleStats(event);
            case "leaderboard" -> handleLeaderboard(event);
            default -> {} // another listener's command
        }
    }

    private void handleStats(SlashCommandInteractionEvent event) {
        ConsoleLog.info("Command", "Stats Command Used");
        logCommand(event);

        User target = event.getOption("user") != null
                ? Objects.requireNonNull(event.getOption("user")).getAsUser()
                : event.getUser();

        String msg;
        synchronized (stats.lock) {
            // Read stats without creating a new entry
            UserStats s = stats.get().users.get(target.getIdLong());
            if (s == null) s = new UserStats();
            msg = "**Stats for " + target.getName() + "**\n" +
                    "Fame (correct): **" + s.correct + "**\n" +
                    "Shame (incorrect): **" + s.incorrect + "**\n" +
                    "Current streak: **" + s.currentStreak + "**\n" +
                    "Best streak: **" + s.bestStreak + "**";
        }

        event.reply(msg).setEphemeral(true).queue();
    }

    private void handleLeaderboard(SlashCommandInteractionEvent event) {
        logCommand(event);
        if (requireGuild(event) == null) return;

        StringBuilder sb = new StringBuilder();
        synchronized (counting.lock) {
            CountingListener.State s = counting.get();
            sb.append("**Guild Streak (this server)**\n");
            sb.append("Last valid: ").append(s.lastNumber).append("\n");
            sb.append("Current streak: ").append(s.globalStreakCurrent).append("\n");
            sb.append("Best streak: ").append(s.globalStreakBest).append("\n\n");
        }

        // Sort under the lock, so a count can't change the numbers halfway through.
        synchronized (stats.lock) {
            sb.append("**Top Fame (global)**\n");
            appendTop10(sb, u -> u.correct);
            sb.append("\n**Top Shame (global)**\n");
            appendTop10(sb, u -> u.incorrect);
        }

        event.reply(sb.toString()).setEphemeral(true).queue();
    }

    /** Call while holding stats.lock. */
    private void appendTop10(StringBuilder sb, ToLongFunction<UserStats> score) {
        List<Map.Entry<Long, UserStats>> top = stats.get().users.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<Long, UserStats> e) -> score.applyAsLong(e.getValue())).reversed())
                .limit(10)
                .toList();

        if (top.isEmpty()) sb.append("(no data yet)\n");
        for (int i = 0; i < top.size(); i++) {
            sb.append(i + 1).append(". <@").append(top.get(i).getKey()).append("> — ")
                    .append(score.applyAsLong(top.get(i).getValue())).append("\n");
        }
    }

    // ----------------------------
    // stats.json. Do not rename fields.
    // ----------------------------

    public static final class State {
        /** userId -> stats */
        @SuppressWarnings("CanBeFinal")
        public Map<Long, UserStats> users = new HashMap<>();

        /** Creates a stats entry if missing. Use for mutation. */
        public UserStats getOrCreate(long userId) {
            return users.computeIfAbsent(userId, k -> new UserStats());
        }
    }

    public static final class UserStats {
        public long correct = 0;
        public long incorrect = 0;

        /** Correct counts in a row by this user (not the channel streak). */
        public long currentStreak = 0;
        public long bestStreak = 0;

        public long lastCorrectAtMs = 0;
        public long lastIncorrectAtMs = 0;

        public long posCounts = 0;
        /** Not used. History from the removed decreasing-count feature. */
        public long negCounts = 0;

        public void onCorrect(long nowMs) {
            correct++;
            currentStreak++;
            if (currentStreak > bestStreak) bestStreak = currentStreak;
            lastCorrectAtMs = nowMs;
        }

        public void onIncorrect(long nowMs) {
            incorrect++;
            currentStreak = 0;
            lastIncorrectAtMs = nowMs;
        }
    }
}
