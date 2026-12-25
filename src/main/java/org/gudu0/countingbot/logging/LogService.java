package org.gudu0.countingbot.logging;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.gudu0.countingbot.BotConfig;
import org.gudu0.countingbot.util.ConsoleLog;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public class LogService {

    public static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");
    public static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BotConfig cfg;
    private volatile JDA jda;

    public LogService(BotConfig cfg) {
        this.cfg = cfg;
    }

    public void attach(JDA jda) {
        this.jda = jda;
    }

    public void logGlobal(String message) {
        ConsoleLog.info("LogService", message);
    }

    public void log(String message) {
        // Always console-log
        ConsoleLog.info("LogService", message);

        JDA j = this.jda;
        if (j == null) return;

        if (!cfg.settings.enableLogs) return;

        MessageChannel ch = j.getChannelById(MessageChannel.class, cfg.logThreadId);
        if (ch == null) {
            ConsoleLog.warn("LogService", "logThreadId not found: " + cfg.logThreadId);
            return;
        }

        ch.sendMessage(message).queue(
                ok -> {},
                err -> ConsoleLog.error("LogService", "Failed sending log: " + err.getMessage(), err)
        );
    }
}
