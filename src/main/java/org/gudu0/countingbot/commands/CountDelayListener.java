package org.gudu0.countingbot.commands;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.gudu0.countingbot.BotConfig;
import org.gudu0.countingbot.util.ConsoleLog;

/**
 * /countdelay [seconds]
 */
public class CountDelayListener extends ListenerAdapter {

    private final BotConfig cfg;

    public CountDelayListener(BotConfig cfg) {
        this.cfg = cfg;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!"countdelay".equals(event.getName())) return;

        if (event.getGuild() == null) {
            event.reply("This command can only be used in a server.").setEphemeral(true).queue();
            return;
        }

        // Admin-only (same rule as before)
        if (event.getMember() == null || !event.getMember().hasPermission(Permission.BAN_MEMBERS)) {
            event.reply("You don't have permission to use this.").setEphemeral(true).queue();
            return;
        }

        Integer seconds = event.getOption("seconds", OptionMapping::getAsInt);
        if (seconds == null) {
            event.reply("Missing seconds.").setEphemeral(true).queue();
            return;
        }

        if (seconds < 0 || seconds > 3600) {
            event.reply("Seconds must be between 0 and 3600.").setEphemeral(true).queue();
            return;
        }

        cfg.settings.countingDelaySeconds = seconds;

        try {
            cfg.save();

            if (ConsoleLog.DEBUG) {
                ConsoleLog.debug("CountDelay", "set delay=" + seconds);
            }

            event.reply("Count delay set to **" + seconds + "s** for this server.").setEphemeral(true).queue();
        } catch (Exception e) {
            ConsoleLog.error("CountDelay", "Failed saving config: " + e.getMessage(), e);
            event.reply("Failed saving config: " + e.getMessage()).setEphemeral(true).queue();
        }
    }
}
