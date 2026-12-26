package org.gudu0.countingbot;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.events.session.SessionDisconnectEvent;
import net.dv8tion.jda.api.events.session.SessionRecreateEvent;
import net.dv8tion.jda.api.events.session.SessionResumeEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Counts disconnects from Discord and shows them in one message per week in the log thread, edited in place.
 * To change the wording, edit {@link #buildMessage}. To change how often a new message starts, edit {@link #periodKey}.
 * <p>
 * Locking: hold store. Lock to read or change the state, but never while calling Discord. Discord's
 * callbacks run later on another thread, so they take the lock themselves.
 */
public class DisconnectListener extends ListenerAdapter {
    private static final DateTimeFormatter PERIOD_KEY   = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter CONSOLE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JsonStore<State> store;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    /** Only count once per disconnect, however many events arrive. Guarded by store.lock. */
    private boolean disconnected = false;

    /** True while a new message is being posted, so a second one isn't. Guarded by store.lock. */
    private boolean creating = false;

    public DisconnectListener(Path path) {
        this.store = new JsonStore<>(path, State.class, State::new, "disconnects.json");
        store.startAutoFlush(30);
    }

    // ----------------------------
    // Events
    // ----------------------------

    @Override
    public void onReady(@NotNull ReadyEvent event) {
        // If the bot was stopped while disconnected, starting it again is the reconnect.
        synchronized (store.lock) {
            startPeriodIfNew();
            disconnected = store.get().lastDisconnectMs > store.get().lastReconnectMs;
        }
        // Always redraw at startup, so a changed format shows right away.
        if (!record(false)) showMessage();

        // Keep checking, so a new period gets its message even if nothing disconnects.
        scheduler.scheduleAtFixedRate(this::ensureMessage, 30, 30, TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(scheduler::shutdown));
    }

    @Override
    public void onSessionDisconnect(@NotNull SessionDisconnectEvent event) {
        if (record(true)) Log.warn("DisconnectReport", "Disconnect at " + ZonedDateTime.now(Log.ZONE).format(CONSOLE_TIME));
    }

    @Override
    public void onSessionResume(@NotNull SessionResumeEvent event) {
        if (record(false)) Log.warn("DisconnectReport", "Resume at " + ZonedDateTime.now(Log.ZONE).format(CONSOLE_TIME));
    }

    @Override
    public void onSessionRecreate(@NotNull SessionRecreateEvent event) {
        if (record(false)) Log.warn("DisconnectReport", "Reconnect with a new session at " + ZonedDateTime.now(Log.ZONE).format(CONSOLE_TIME));
    }

    /** Saves a disconnect or reconnect and updates the message. Returns false if it was already recorded. */
    private boolean record(boolean nowDisconnected) {
        synchronized (store.lock) {
            if (disconnected == nowDisconnected) return false;
            disconnected = nowDisconnected;

            startPeriodIfNew();
            State st = store.get();
            if (nowDisconnected) {
                st.disconnects++;
                st.lastDisconnectMs = System.currentTimeMillis();
            } else {
                st.lastReconnectMs = System.currentTimeMillis();
            }
            save();
        }
        showMessage();
        return true;
    }

    // ----------------------------
    // Periods
    // ----------------------------

    /** The Monday of the week a moment is in, as yyyy-MM-dd. When this changes, the counters reset and a new message is posted. */
    private static String periodKey(ZonedDateTime time) {
        return time.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).format(PERIOD_KEY);
    }

    /** Call while holding store.lock. */
    private void startPeriodIfNew() {
        State st = store.get();
        String period = periodKey(ZonedDateTime.now(Log.ZONE));
        if (period.equals(st.date)) return;

        st.date = period;
        st.messageId = 0;
        st.disconnects = 0;
        st.lastDisconnectMs = 0;
        st.lastReconnectMs = 0;
        save(); // even if posting the message fails
    }

    // ----------------------------
    // Message
    // ----------------------------

    /**
     * The message. To switch layout, comment out the active return line and uncomment another.
     * Exactly one must be active. Discord shows the {@code <t:...>} times in each reader's own time zone.
     */
    private static MessageEmbed buildMessage(State st) {
        boolean none = st.disconnects == 0;
        // An older reconnect time belongs to an earlier disconnect.
        boolean isBack = st.lastReconnectMs >= st.lastDisconnectMs;

        String week = "<t:" + LocalDate.parse(st.date, PERIOD_KEY).atStartOfDay(Log.ZONE).toEpochSecond() + ":D>"; // 21 December 2026
        String last = none ? "None" : "<t:" + st.lastDisconnectMs / 1000 + ":R>"; // 2 hours ago
        String offline = none ? "" : isBack ? "offline for " + formatDuration(st.lastReconnectMs - st.lastDisconnectMs) : "not back yet";

        EmbedBuilder eb = new EmbedBuilder();
        eb.setColor(none ? 0x2ecc71 : isBack ? 0xe67e22 : 0xe74c3c); // green, orange or red stripe

        // Rows
        return eb.setTitle("🔌 Disconnects").setDescription("**Week of:** " + week + "\n**Disconnects:** " + st.disconnects + "\n**Last:** " + last + (none ? "" : ", " + offline)).build();

        // Compact: the number as the title, with the week in small grey text
        // return eb.setTitle("🔌 " + st.disconnects + (st.disconnects == 1 ? " disconnect" : " disconnects")).setDescription((none ? "" : "Last " + last + ", " + offline + "\n") + "-# Week of " + week).build();
    }

    /** For example "under 1s", "45s", "8m 31s" or "2h 5m". */
    private static String formatDuration(long ms) {
        long s = ms / 1000;
        if (s < 1) return "under 1s";
        if (s < 60) return s + "s";
        if (s < 3600) return s / 60 + "m " + s % 60 + "s";
        return s / 3600 + "h " + s % 3600 / 60 + "m";
    }

    /** Posts this period's message if there isn't one yet. */
    private void ensureMessage() {
        try {
            synchronized (store.lock) {
                startPeriodIfNew();
                if (store.get().messageId != 0) return;
            }
            showMessage();
        } catch (RuntimeException e) {
            // Uncaught, this would stop the scheduler for good.
            Log.error("DisconnectReport", "Message check failed: " + e.getMessage(), e);
        }
    }

    /** Edits this period's message to match the counters, or posts it if there is none. */
    private void showMessage() {
        MessageChannel ch = Log.channel();
        if (ch == null) return;

        long messageId;
        String period;
        MessageEmbed content;
        synchronized (store.lock) {
            State st = store.get();
            messageId = st.messageId;
            period = st.date;
            content = buildMessage(st);
            if (messageId == 0) {
                if (creating) return; // it will be updated once it's posted
                creating = true;
            }
        }

        try {
            if (messageId == 0) {
                postMessage(ch, period, content);
            } else {
                editMessage(ch, messageId, content);
            }
        } catch (RuntimeException e) {
            // JDA throws right here if a permission is missing.
            if (messageId == 0) stopCreating();
            Log.error("DisconnectReport", "Failed to update disconnect message: " + e.getMessage(), e);
        }
    }

    private void postMessage(MessageChannel ch, String period, MessageEmbed content) {
        ch.sendMessageEmbeds(content).queue(
                msg -> {
                    synchronized (store.lock) {
                        creating = false;
                        State st = store.get();
                        if (!period.equals(st.date)) return; // a new period started; it gets its own message
                        st.messageId = msg.getIdLong();
                        save();
                    }
                    updateIfChanged(content);
                },
                err -> {
                    stopCreating(); // the next check tries again
                    Log.error("DisconnectReport", "Failed to create disconnect message: " + err.getMessage(), err);
                }
        );
    }

    private void editMessage(MessageChannel ch, long messageId, MessageEmbed content) {
        ch.editMessageEmbedsById(messageId, content).setContent("").queue(
                ok -> updateIfChanged(content),
                err -> {
                    if (err instanceof ErrorResponseException e && e.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE) {
                        Log.warn("DisconnectReport", "Disconnect message was deleted; posting a new one.");
                        synchronized (store.lock) {
                            if (store.get().messageId != messageId) return; // already replaced
                            store.get().messageId = 0;
                            save();
                        }
                        showMessage();
                        return;
                    }
                    Log.error("DisconnectReport", "Failed to edit disconnect message: " + err.getMessage(), err);
                }
        );
    }

    /** If the counters changed while Discord was busy with this message, shows the new ones. */
    private void updateIfChanged(MessageEmbed shown) {
        synchronized (store.lock) {
            if (buildMessage(store.get()).equals(shown)) return;
        }
        showMessage();
    }

    private void stopCreating() {
        synchronized (store.lock) {
            creating = false;
        }
    }

    // ----------------------------
    // disconnects.json. Do not rename fields.
    // ----------------------------

    private void save() {
        try {
            store.markDirty();
            store.flushNow();
        } catch (IOException e) {
            Log.error("DisconnectReport", "Failed to save disconnects: " + e.getMessage(), e);
        }
    }

    public static final class State {
        /** The period these counters are for, from periodKey (yyyy-MM-dd). */
        public String date;
        /** The message we edit. 0 = not posted yet. */
        public long messageId = 0;
        public int disconnects = 0;

        public long lastDisconnectMs = 0;
        public long lastReconnectMs = 0;
    }
}
