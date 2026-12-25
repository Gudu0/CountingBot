package org.gudu0.countingbot;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.gudu0.countingbot.util.ConsoleLog;
import org.gudu0.countingbot.util.JsonStore;

import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The counting goal: goals.json and the one goal message in the counting channel, which is edited in place.
 * <p>
 * Locking: hold store.lock to read or change the goal, but never while calling Discord. Discord's
 * callbacks run later on another thread, so they take the lock themselves.
 */
public class GoalsService {
    /** The goal message is edited at most this often while counting. */
    private static final long UPDATE_PERIOD_SECONDS = 15;

    private final BotConfig cfg;
    private final JsonStore<State> store;
    private final JsonStore<CountingListener.State> counting;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean dirty = new AtomicBoolean(true); // true so we render once at boot

    /** True while a new goal message is being posted, so a second one isn't. Guarded by store.lock. */
    private boolean creating = false;

    private volatile JDA jda;

    public GoalsService(BotConfig cfg, Path path, JsonStore<CountingListener.State> counting) {
        this.cfg = cfg;
        this.store = new JsonStore<>(path, State.class, State::new, "goals.json");
        this.counting = counting;
        store.startAutoFlush(10);
    }

    /** Shows the goal message and keeps it up to date. Call once JDA is ready. */
    public void attach(JDA jda) {
        this.jda = jda;
        refreshMessage();

        ConsoleLog.info("Goals - attach","Starting scheduler");
        scheduler.scheduleAtFixedRate(() -> {
            if (dirty.get()) refreshMessage();
        }, UPDATE_PERIOD_SECONDS, UPDATE_PERIOD_SECONDS, TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(scheduler::shutdown));
    }

    // ----------------------------
    // Goal
    // ----------------------------

    /** Call this when progress *might* have changed (valid count, resync, etc.) */
    public void markDirty() {
        dirty.set(true);
    }

    /** True if counting this number reaches the current goal. */
    public boolean isGoalNumber(long number) {
        synchronized (store.lock) {
            return store.get().active && store.get().target == number;
        }
    }

    /** Sets the goal and updates the message right away. */
    public void setGoal(long target, long setByUserId, Long deadlineAtMillis) {
        changeGoal(true, target, setByUserId, deadlineAtMillis);
    }

    public void clearGoal() {
        changeGoal(false, 0, 0, null);
    }

    private void changeGoal(boolean active, long target, long setByUserId, Long deadlineAtMillis) {
        synchronized (store.lock) {
            State gs = store.get();
            gs.active = active;
            gs.target = target;
            gs.setByUserId = setByUserId;
            gs.setAtMillis = System.currentTimeMillis();
            gs.deadlineAtMillis = deadlineAtMillis;
            gs.lastRenderedNumber = Long.MIN_VALUE; // re-render even if the count didn't change
            store.markDirty();
        }
        markDirty();
        refreshMessage();
    }

    // ----------------------------
    // Goal message
    // ----------------------------

    /** Edits the goal message, or posts one if there is none. */
    private void refreshMessage() {
        try {
            JDA j = this.jda;
            if (j == null) return;

            TextChannel ch = j.getTextChannelById(cfg.countingChannelId);
            if (ch == null) return;

            long messageId;
            synchronized (store.lock) {
                messageId = store.get().goalMessageId;
            }

            if (messageId == 0) {
                createMessage(ch);
            } else {
                ch.retrieveMessageById(messageId).queue(this::renderTo, err -> onMessageNotFetched(ch, messageId, err));
            }
        } catch (RuntimeException e) {
            // JDA throws right here if a permission is missing. Uncaught, that would stop the scheduler for good.
            ConsoleLog.error("Goals", "Failed to update goal message: " + e.getMessage(), e);
        }
    }

    private void onMessageNotFetched(TextChannel ch, long messageId, Throwable err) {
        boolean deleted = err instanceof ErrorResponseException e && e.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE;
        if (!deleted) {
            // Probably a connection problem. The message still exists, so don't post a second one.
            dirty.set(true); // retry on the next tick
            ConsoleLog.warn("Goals", "Couldn't fetch the goal message, will retry: " + err.getMessage());
            return;
        }

        synchronized (store.lock) {
            if (store.get().goalMessageId != messageId) return; // already replaced
            store.get().goalMessageId = 0;
            store.markDirty();
        }
        try {
            createMessage(ch);
        } catch (RuntimeException e) {
            dirty.set(true); // retry on the next tick
            ConsoleLog.error("Goals", "Failed to create goal message: " + e.getMessage(), e);
        }
    }

    private void createMessage(TextChannel ch) {
        synchronized (store.lock) {
            if (creating || store.get().goalMessageId != 0) return;
            creating = true;
        }

        try {
            ch.sendMessageEmbeds(buildGoalEmbed()).queue(
                    msg -> {
                        synchronized (store.lock) {
                            creating = false;
                            store.get().goalMessageId = msg.getIdLong();
                            store.markDirty();
                        }
                        ConsoleLog.info("Goals", "Created goal message id=" + msg.getId());
                        renderTo(msg); // catches anything that changed while it was being posted
                        // Try pin (optional; ignore failures)
                        msg.pin().queue(ok -> {}, err -> ConsoleLog.warn("Goals", "Goal pinning failed."));
                    },
                    err -> {
                        stopCreating();
                        ConsoleLog.error("Goals", "Failed to create goal message");
                    }
            );
        } catch (RuntimeException e) {
            stopCreating();
            throw e;
        }
    }

    private void stopCreating() {
        synchronized (store.lock) {
            creating = false;
        }
        dirty.set(true); // retry on the next tick
    }

    private void renderTo(Message msg) {
        long number;
        MessageEmbed embed;
        synchronized (store.lock) {
            State gs = store.get();
            // Clear the flag before reading, so a change that lands during the edit gets its own edit.
            boolean wasDirty = dirty.getAndSet(false);
            number = lastNumber();

            // De-dupe: don’t edit if nothing meaningful changed.
            if (gs.lastRenderedNumber == number && !wasDirty) return;

            // If active goal, but bad target, treat as inactive.
            if (gs.active && gs.target <= 0) gs.active = false;

            embed = buildEmbed(gs, number);
        }

        msg.editMessageEmbeds(embed).queue(
                ok -> {
                    synchronized (store.lock) {
                        store.get().lastRenderedNumber = number;
                        store.markDirty();
                    }
                    if (ConsoleLog.DEBUG) {
                        ConsoleLog.debug("Goals", "Edited goal message id=" + msg.getId() + " lastNumber=" + number);
                    }
                },
                err -> {
                    dirty.set(true); // retry on the next tick
                    ConsoleLog.error("Goals","Failed to edit goals message.");
                }
        );
    }

    private long lastNumber() {
        synchronized (counting.lock) {
            return counting.get().lastNumber;
        }
    }

    // ----------------------------
    // Embed
    // ----------------------------

    public MessageEmbed buildGoalEmbed() {
        synchronized (store.lock) {
            return buildEmbed(store.get(), lastNumber());
        }
    }

    /** Call while holding store.lock. */
    private static MessageEmbed buildEmbed(State gs, long lastNumber) {
        long nowMs = System.currentTimeMillis();

        EmbedBuilder eb = new EmbedBuilder();
        eb.setTitle("Counting Goal");
        eb.setColor(0x2ecc71); // green stripe

        if (!gs.active) {
            eb.setDescription("No active goal");
            eb.addField("Progress", progressBlock(-1, -1, nowMs), false);
            return eb.build();
        }

        eb.setDescription("Reach " + gs.target);

        eb.addField("Set by", gs.setByUserId != 0 ? "<@" + gs.setByUserId + ">" : "Unknown", true);
        eb.addField("Target", String.valueOf(gs.target), true);

        String deadlineStr = "None";
        if (gs.deadlineAtMillis != null) {
            deadlineStr = "<t:" + (gs.deadlineAtMillis / 1000) + ":R>";
        }
        eb.addField("Deadline", deadlineStr, true);

        eb.addField("Progress", progressBlock(Math.max(0, lastNumber), gs.target, nowMs), false);
        return eb.build();
    }

    private static String progressBlock(long value, long target, long nowMs) {
        if (target <= 0) {
            return "`" + "░".repeat(22) + "` 0%\n0 / 0\n<t:" + (nowMs / 1000) + ":F>";
        }

        double pct = (double) value / (double) target;
        if (pct < 0) pct = 0;
        if (pct > 1) pct = 1;

        int percent = (int) Math.floor(pct * 100.0);

        int width = 22; // tweak if you want longer/shorter
        int filled = (int) Math.round(pct * width);
        if (filled < 0) filled = 0;
        if (filled > width) filled = width;

        String bar = "`" + "█".repeat(filled) + "░".repeat(width - filled) + "`";

        return bar + " " + percent + "%\n"
                + value + " / " + target + "\n"
                + "<t:" + (nowMs / 1000) + ":F>";
    }

    // ----------------------------
    // goals.json. Do not rename fields.
    // ----------------------------

    public static final class State {
        /** The bot's message in the counting channel that we edit. 0 = none yet. */
        public long goalMessageId = 0;

        /** If false, the message stays but shows "No active goal". */
        public boolean active = false;

        public long target = 0;
        public long setByUserId = 0;
        public long setAtMillis = 0;
        public Long deadlineAtMillis = null; // optional

        /** The count when the message was last edited, so it isn't edited for nothing. */
        public long lastRenderedNumber = Long.MIN_VALUE;
    }
}
