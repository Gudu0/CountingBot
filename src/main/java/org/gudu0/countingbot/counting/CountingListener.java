package org.gudu0.countingbot.counting;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.message.MessageDeleteEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.BotConfig;
import org.gudu0.countingbot.achievements.AchievementTrigger;
import org.gudu0.countingbot.achievements.AchievementsService;
import org.gudu0.countingbot.goals.GoalsService;
import org.gudu0.countingbot.goals.GoalsStore;
import org.gudu0.countingbot.logging.LogService;
import org.gudu0.countingbot.stats.StatsStore;
import org.gudu0.countingbot.stats.UserStats;
import org.gudu0.countingbot.util.ConsoleLog;
import org.jetbrains.annotations.NotNull;

import java.util.function.Consumer;

public class CountingListener extends ListenerAdapter {

    private static final int RESYNC_HISTORY = 10;

    private final BotConfig cfg;
    private final StateStore stateStore;
    private final GoalsStore goalsStore;
    private final StatsStore stats;
    private final LogService logs;
    private final GoalsService goals;
    private final AchievementsService achievements;

    public CountingListener(BotConfig cfg, StateStore stateStore, GoalsStore goalsStore, StatsStore stats, LogService logs, GoalsService goals, AchievementsService achievements) {
        this.cfg = cfg;
        this.stateStore = stateStore;
        this.goalsStore = goalsStore;
        this.stats = stats;
        this.logs = logs;
        this.goals = goals;
        this.achievements = achievements;
    }

    @Override
    public void onReady(@NotNull ReadyEvent event) {
        resyncNow(event.getJDA(), r -> {
            if (r.found()) {
                if (ConsoleLog.DEBUG) {
                    ConsoleLog.debug("Resync", "init: last=" + r.number() + " user=" + r.userId());
                }
            } else {
                ConsoleLog.warn("Resync", "init: no valid count found");
            }
        });
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {

        if (!event.isFromGuild()) return;

        if (event.getChannel().getIdLong() != cfg.countingChannelId) return;

        Message msg = event.getMessage();

        //Gudu Check
        if (msg.getAuthor().getIdLong() == BotConfig.OWNER_ID) {
            //Special Check
            String gudumsg = msg.getContentRaw();
            if (gudumsg.startsWith("!")) {
                return;
            }
        }

        CountVerifier.Parsed parsed = CountVerifier.parseStrictCount(msg);



        if (parsed == null) {
            // Not a strict number -> invalid (delete if enforced)
            logDecision("INVALID (not strict integer)", msg);
            markIncorrect(msg);
            if (cfg.settings.enforceDelete) delete(msg);
            return;
        }

        // Pull state under lock (we need a consistent snapshot for rules)
        long expected;
        long lastNumber;
        long lastUserId;
        Long lastTime;

        synchronized (stateStore.lock) {
            CountingState st = stateStore.state();
            lastNumber = st.lastNumber;
            lastUserId = st.lastUserId;
            expected = st.lastNumber + 1;
            lastTime = st.userLastValidCountAt.get(parsed.authorId());
        }

        // init start behavior
        if (lastNumber == -1) {
            accept(parsed, msg, "ACCEPT (init start)");
            return;
        }

        // Wrong number
        if (parsed.number() != expected) {

            logDecision("INVALID (expected " + expected + ", got " + parsed.number() + ")", msg);

            // Saboteur hook: someone caused someone else to fail (same as before)
            if (parsed.number() == lastNumber && lastUserId != 0 && parsed.authorId() != lastUserId) {
                achievements.unlockById(lastUserId, "cause_fail");
            }

            markIncorrect(msg);
            if (cfg.settings.enforceDelete) delete(msg);
            return;
        }

        // Same user twice
        if (parsed.authorId() == lastUserId) {
            logDecision("INVALID (same user twice)", msg);
            markIncorrect(msg);
            if (cfg.settings.enforceDelete) delete(msg);
            return;
        }

        // Cooldown (only between VALID counts)
        if (lastTime != null) {
            long now = System.currentTimeMillis();
            long minGapMs = cfg.settings.countingDelaySeconds * 1000L;
            if (now - lastTime < minGapMs) {
                logDecision("INVALID (cooldown " + cfg.settings.countingDelaySeconds + "s)", msg);

                // Not shaming cooldown violations (by design)
                if (cfg.settings.enforceDelete) delete(msg);
                return;
            }
        }

        accept(parsed, msg, "ACCEPT");
    }

    @Override
    public void onMessageDelete(MessageDeleteEvent event) {
        if (event.getChannel().getIdLong() != cfg.countingChannelId) return;

        long deletedId = event.getMessageIdLong();

        boolean shouldResync;
        synchronized (stateStore.lock) {
            long lastMsgId = stateStore.state().lastMessageId;
            shouldResync = (lastMsgId == 0 || deletedId == lastMsgId);
        }

        if (!shouldResync) return;

        ConsoleLog.warn("Counting", "last count message deleted (or unknown). Resyncing...");
        logs.log("Last accepted count was deleted; global streak reset and resync triggered.");

        synchronized (stateStore.lock) {
            stateStore.state().globalStreakCurrent = 0;
            stateStore.markDirty();
        }

        goals.markDirty();

        resyncNow(event.getJDA(), r -> {
            if (r.found()) {
                if (ConsoleLog.DEBUG) {
                    ConsoleLog.debug("Resync", "post-delete: last=" + r.number() + " user=" + r.userId());
                }
            } else {
                ConsoleLog.warn("Resync", "post-delete: no valid count found");
            }
        });
    }

    // ----------------------------
    // Core actions
    // ----------------------------

    private void accept(CountVerifier.Parsed parsed, Message msg, String reason) {
        long now = System.currentTimeMillis();

        // Update counting state (guild-local)
        synchronized (stateStore.lock) {
            CountingState st = stateStore.state();
            st.lastNumber = parsed.number();
            st.lastUserId = parsed.authorId();
            st.lastMessageId = msg.getIdLong();
            st.userLastValidCountAt.put(parsed.authorId(), now);

            st.globalStreakCurrent++;
            if (st.globalStreakCurrent > st.globalStreakBest) st.globalStreakBest = st.globalStreakCurrent;

            stateStore.markDirty();
        }

        // Update global stats (bot-wide)
        synchronized (stats.lock) {
            UserStats us = stats.data().getOrCreate(parsed.authorId());
            us.onCorrect(now);
            us.posCounts++;
            stats.markDirty();
        }

        achievements.onTrigger(AchievementTrigger.VALID_COUNT, parsed.authorId());

        // Goal winner check (guild-local goal)
        synchronized (goalsStore.lock) {
            if (goalsStore.state().active && parsed.number() == goalsStore.state().target) {
                achievements.unlockById(parsed.authorId(), "goal_winner");
            }
        }

        goals.markDirty();

        logDecision(reason, msg);
    }
    private void markIncorrect(Message msg) {
        long now = System.currentTimeMillis();

        synchronized (stats.lock) {
            stats.data().getOrCreate(msg.getAuthor().getIdLong()).onIncorrect(now);
            stats.markDirty();
        }

        synchronized (stateStore.lock) {
            stateStore.state().globalStreakCurrent = 0;
            stateStore.markDirty();
        }

        achievements.onTrigger(AchievementTrigger.INVALID_COUNT, msg.getAuthor().getIdLong());
        goals.markDirty();
    }
    private void delete(Message msg) {
        msg.delete().queue(
                ok -> { },
                err -> {
                    ConsoleLog.error("Counting", "delete failed: " + err.getMessage(), err);

                    // Turn deletion off rather than keep failing.
                    cfg.disableEnforceDelete("delete failure: " + err.getMessage());
                }
        );

        logs.log("Deleted invalid count by " + msg.getAuthor().getName() + ": " + parseDeleteMessage(msg.getContentRaw()));
    }


    private String parseDeleteMessage(String msg) {
        if (msg == null) return "";

        return msg
            .replaceAll("https?://\\S+", "<>")
            .replaceAll("www\\.\\S+", "<>")
            .replaceAll("\\s{2,}", "<>")
            .trim();
    }
    private void logDecision(String reason, Message msg) {
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Counting",
                    reason
                            + " | author=" + msg.getAuthor().getId()
                            + " name=" + msg.getAuthor().getName()
                            + " content=\"" + msg.getContentRaw() + "\"");
        }
    }
    public void resyncNow(JDA jda, Consumer<ResyncResult> cb) {
        TextChannel ch = jda.getTextChannelById(cfg.countingChannelId);
        if (ch == null) {
            ConsoleLog.warn("Resync", "counting channel not found / not visible.");
            cb.accept(new ResyncResult(false, -1, 0, 0));
            return;
        }

        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Resync", "Starting resync (retrievePast=" + RESYNC_HISTORY + ") channelId=" + cfg.countingChannelId);
        }

        ch.getHistory().retrievePast(RESYNC_HISTORY).queue(history -> {
            CountVerifier.Parsed found = null;
            Message foundMsg = null;

            for (Message m : history) {
                CountVerifier.Parsed p = CountVerifier.parseStrictCount(m);
                if (p != null) {
                    found = p;
                    foundMsg = m;
                    if (ConsoleLog.DEBUG) {
                        ConsoleLog.debug("Resync", "Found last valid: n=" + found.number() + " userId=" + found.authorId() + " msgId=" + foundMsg.getId());
                    }
                    break;
                }
            }

            if (found == null) {
                synchronized (stateStore.lock) {
                    stateStore.state().lastNumber = -1;
                    stateStore.state().lastUserId = 0;
                    stateStore.state().lastMessageId = 0;
                    stateStore.markDirty();
                }
                ConsoleLog.warn("Resync", "No valid count found in recent history");
                cb.accept(new ResyncResult(false, -1, 0, 0));
                return;
            }

            synchronized (stateStore.lock) {
                stateStore.state().lastNumber = found.number();
                stateStore.state().lastUserId = found.authorId();
                stateStore.state().lastMessageId = foundMsg.getIdLong();
                stateStore.markDirty();
            }

            goals.markDirty();

            cb.accept(new ResyncResult(true, found.number(), found.authorId(), foundMsg.getIdLong()));
        }, err -> {
            ConsoleLog.error("Resync", "History fetch failed: " + err.getMessage(), err);
            cb.accept(new ResyncResult(false, -1, 0, 0));
        });
    }

    public record ResyncResult(boolean found, long number, long userId, long messageId) {}
}
