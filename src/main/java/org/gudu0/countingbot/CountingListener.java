package org.gudu0.countingbot;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageType;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.message.MessageDeleteEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.logging.LogService;
import org.gudu0.countingbot.util.ConsoleLog;
import org.gudu0.countingbot.util.JsonStore;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

public class CountingListener extends ListenerAdapter {

    private static final int RESYNC_HISTORY = 10;

    private final BotConfig cfg;
    private final JsonStore<State> stateStore;
    private final JsonStore<StatsListener.State> stats;
    private final LogService logs;
    private final GoalsService goals;
    private final Achievements achievements;

    public CountingListener(BotConfig cfg, JsonStore<State> stateStore, JsonStore<StatsListener.State> stats, LogService logs, GoalsService goals, Achievements achievements) {
        this.cfg = cfg;
        this.stateStore = stateStore;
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

        // This bot's own messages (the goal message) are not counts. Other bots and webhooks may count.
        if (msg.getAuthor().getIdLong() == event.getJDA().getSelfUser().getIdLong()) {
            tidyPinNotice(msg);
            return;
        }

        //Gudu Check
        if (msg.getAuthor().getIdLong() == BotConfig.OWNER_ID) {
            //Special Check
            String gudumsg = msg.getContentRaw();
            if (gudumsg.startsWith("!")) {
                return;
            }
        }

        Parsed parsed = parseStrictCount(msg);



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
            State st = stateStore.get();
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
            long lastMsgId = stateStore.get().lastMessageId;
            shouldResync = (lastMsgId == 0 || deletedId == lastMsgId);
        }

        if (!shouldResync) return;

        ConsoleLog.warn("Counting", "last count message deleted (or unknown). Resyncing...");
        logs.log("Last accepted count was deleted; global streak reset and resync triggered.");

        synchronized (stateStore.lock) {
            stateStore.get().globalStreakCurrent = 0;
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

    private void accept(Parsed parsed, Message msg, String reason) {
        long now = System.currentTimeMillis();

        // Update counting state (guild-local)
        synchronized (stateStore.lock) {
            State st = stateStore.get();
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
            StatsListener.UserStats us = stats.get().getOrCreate(parsed.authorId());
            us.onCorrect(now);
            us.posCounts++;
            stats.markDirty();
        }

        achievements.onTrigger(Achievements.Trigger.VALID_COUNT, parsed.authorId());

        if (goals.isGoalNumber(parsed.number())) {
            achievements.unlockById(parsed.authorId(), "goal_winner");
        }

        goals.markDirty();

        logDecision(reason, msg);
    }
    private void markIncorrect(Message msg) {
        long now = System.currentTimeMillis();

        synchronized (stats.lock) {
            stats.get().getOrCreate(msg.getAuthor().getIdLong()).onIncorrect(now);
            stats.markDirty();
        }

        synchronized (stateStore.lock) {
            stateStore.get().globalStreakCurrent = 0;
            stateStore.markDirty();
        }

        achievements.onTrigger(Achievements.Trigger.INVALID_COUNT, msg.getAuthor().getIdLong());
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


    /** Discord posts "pinned a message" as this bot when it pins the goal message. Not a wrong count, just clutter. */
    private void tidyPinNotice(Message msg) {
        if (msg.getType() != MessageType.CHANNEL_PINNED_ADD || !cfg.settings.enforceDelete) return;
        msg.delete().queue(ok -> {}, err -> ConsoleLog.warn("Counting", "Couldn't delete pin notice: " + err.getMessage()));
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
            Parsed found = null;
            Message foundMsg = null;

            for (Message m : history) {
                Parsed p = parseStrictCount(m);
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
                    stateStore.get().lastNumber = -1;
                    stateStore.get().lastUserId = 0;
                    stateStore.get().lastMessageId = 0;
                    stateStore.markDirty();
                }
                ConsoleLog.warn("Resync", "No valid count found in recent history");
                cb.accept(new ResyncResult(false, -1, 0, 0));
                return;
            }

            synchronized (stateStore.lock) {
                stateStore.get().lastNumber = found.number();
                stateStore.get().lastUserId = found.authorId();
                stateStore.get().lastMessageId = foundMsg.getIdLong();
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

    // ----------------------------
    // Number parsing
    // ----------------------------

    /**
     * Strict integer parse (matches your rules):
     * - entire content must be digits ONLY, with optional comma thousands-separators in valid positions
     * - no negatives
     * - no leading zeros unless "0"
     */
    private static Parsed parseStrictCount(Message msg) {
        String s = msg.getContentRaw(); // DO NOT trim; whitespace is invalid
        if (s == null || s.isEmpty()) return null;

        int charsSinceComma = 0;
        boolean sawComma = false;
        for (int i = s.length() - 1; i >= 0; i--) {
            char currentCharacter = s.charAt(i);
            if (currentCharacter >= '0' && currentCharacter <= '9') {
                charsSinceComma++;
            } else if (currentCharacter == ',') {
                sawComma = true;
                if (charsSinceComma == 3) {
                    charsSinceComma = 0;
                } else {
                    return null;
                }
            } else {
                return null; //anything not a number or comma is invalid.
            }
        }
        // Leftmost group: 1-3 digits if commas were used, any length (>=1) if not.
        if (charsSinceComma < 1 || (sawComma && charsSinceComma > 3)) {
            return null;
        }
        if (s.charAt(0) == '0' && s.length() > 1) {
            return null; // no leading zeros unless the whole content is "0"
        }

        try {
            long n = Long.parseLong(s.replace(",", ""));
            return new Parsed(n, msg.getAuthor().getIdLong());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record Parsed(long number, long authorId) {}

    // ----------------------------
    // state.json. Do not rename fields.
    // ----------------------------

    public static final class State {
        public long lastNumber = -1;
        public long lastUserId = 0;
        public long lastMessageId = 0;
        /** Correct counts in a row by everyone in the channel. */
        public long globalStreakCurrent = 0;
        public long globalStreakBest = 0;

        /** userId -> last time (millis) they made a VALID count */
        @SuppressWarnings("CanBeFinal")
        public Map<Long, Long> userLastValidCountAt = new HashMap<>();
    }
}
