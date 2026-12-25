package org.gudu0.countingbot;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Everywhere the bot logs to: the console, and the log thread in Discord. */
public final class Log {
    private Log() {}

    /** Time zone for dates shown in Discord. */
    public static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");

    // ----------------------------
    // Console
    // ----------------------------

    /** Set to true for debug lines in the console. */
    @SuppressWarnings("CanBeFinal")
    public static volatile boolean DEBUG = false;

    private static final String ESC = "\u001B[";

    private static final DateTimeFormatter CONSOLE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
                    .withZone(ZoneId.systemDefault());

    private static String fmt(String level, String tag, String msg) {
        return "[" + CONSOLE_TIME.format(Instant.now()) + "] [" + level + "] [" + tag + "] " + msg;
    }

    public static void info(String tag, String msg) {
        System.out.println(fmt("INFO", tag, msg));
    }

    public static void warn(String tag, String msg) {
        System.out.println(fmt(ESC + "93m" + "WARN" + ESC + "0m", tag, msg));
    }

    public static void debug(String tag, String msg) {
        if (!DEBUG) return;
        System.out.println(fmt(ESC + "32m" + "DEBUG" + ESC + "0m", tag, msg));
    }

    public static void error(String tag, String msg) {
        System.err.println(fmt(ESC + "31m" + "ERROR" + ESC + "0m", tag, msg));
    }

    public static void error(String tag, String msg, Throwable t) {
        error(tag, msg);
        if (t != null) t.printStackTrace(System.err);
    }

    // ----------------------------
    // Discord log thread
    // ----------------------------

    private static volatile JDA jda;

    /** Until this is called, nothing goes to Discord. */
    public static void attach(JDA jda) {
        Log.jda = jda;
    }

    /** The log thread, or null if logs are turned off (/setup setenablelogs) or it can't be found. */
    public static MessageChannel channel() {
        JDA j = jda;
        BotConfig cfg = BotConfig.active();
        if (j == null || !cfg.settings.enableLogs) return null;

        MessageChannel ch = j.getChannelById(MessageChannel.class, cfg.logThreadId);
        if (ch == null) warn("Log", "logThreadId not found: " + cfg.logThreadId);
        return ch;
    }

    /** Writes a line to the console and the log thread. */
    public static void discord(String message) {
        info("Log", message);

        MessageChannel ch = channel();
        if (ch == null) return;

        ch.sendMessage(message).queue(
                ok -> {},
                err -> error("Log", "Failed sending log: " + err.getMessage(), err)
        );
    }
}
