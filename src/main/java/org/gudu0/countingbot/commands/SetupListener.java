package org.gudu0.countingbot.commands;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.BotConfig;
import org.gudu0.countingbot.util.ConsoleLog;

import java.util.Objects;

/**
 * /setup ...
 * <p>
 * Changes the settings in config.json. They take effect without a restart.
 */
public class SetupListener extends ListenerAdapter {

    private final BotConfig cfg;

    public SetupListener(BotConfig cfg) {
        this.cfg = cfg;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.getName().equals("setup")) return;

        logCommand(event);

        if (event.getGuild() == null) {
            event.reply("This command can only be used in a server.")
                    .setEphemeral(true).queue();
            return;
        }

        // Admin gate: keep it strict.
        boolean isAdmin =
                event.getMember() != null &&
                        (event.getMember().hasPermission(Permission.MANAGE_SERVER)
                                || event.getMember().hasPermission(Permission.BAN_MEMBERS));

        if (!isAdmin) {
            event.reply("You don't have permission to use /setup.")
                    .setEphemeral(true).queue();
            ConsoleLog.warn("Setup", "Denied (missing perms) userId=" + event.getUser().getId());
            return;
        }

        String sub = event.getSubcommandName();
        if (sub == null) {
            event.reply("Missing subcommand. Use /setup status or /setup setdelay ...")
                    .setEphemeral(true).queue();
            return;
        }

        switch (sub) {
            case "status" -> {
                String msg = buildStatus(event.getGuild());
                event.reply(msg).setEphemeral(true).queue();
            }

            case "setdelay" -> {
                long seconds = Objects.requireNonNull(event.getOption("seconds")).getAsLong();
                if (seconds < 0 || seconds > 3600) {
                    event.reply("Seconds must be between 0 and 3600.")
                            .setEphemeral(true).queue();
                    return;
                }

                cfg.settings.countingDelaySeconds = (int) seconds;
                saveConfig("setdelay", "countingDelaySeconds=" + cfg.settings.countingDelaySeconds);

                event.reply("Cooldown delay set to " + cfg.settings.countingDelaySeconds + " seconds.")
                        .setEphemeral(true).queue();
            }

            case "setenforcedelete" -> {
                boolean enabled = Objects.requireNonNull(event.getOption("enabled")).getAsBoolean();
                cfg.settings.enforceDelete = enabled;
                saveConfig("setenforcedelete", "enforceDelete=" + cfg.settings.enforceDelete);

                // If they tried enabling, cfg.check may flip it back off and persist it.
                cfg.check(event.getJDA());

                event.reply("enforceDelete is now " + cfg.settings.enforceDelete
                                + (enabled && !cfg.settings.enforceDelete ? " (auto-disabled: missing perms or invalid channel)" : ""))
                        .setEphemeral(true).queue();

            }

            case "setenablelogs" -> {
                boolean enabled = Objects.requireNonNull(event.getOption("enabled")).getAsBoolean();

                cfg.settings.enableLogs = enabled;
                saveConfig("setenablelogs", "enableLogs=" + cfg.settings.enableLogs);

                event.reply("enableLogs set to " + cfg.settings.enableLogs + ".")
                        .setEphemeral(true).queue();
            }

            default -> event.reply("Unknown subcommand: " + sub).setEphemeral(true).queue();
        }
    }

    private void saveConfig(String action, String detail) {
        try {
            cfg.save();
            ConsoleLog.info("Setup", "Saved config: action=" + action + " " + detail);
        } catch (Exception e) {
            ConsoleLog.error("Setup", "Failed saving config: " + e.getMessage(), e);
        }
    }

    private String buildStatus(Guild g) {
        return "**Setup Status — " + g.getName() + "**\n"
                + "- countingChannel: <#" + cfg.countingChannelId + ">\n"
                + "- delaySeconds: " + cfg.settings.countingDelaySeconds + "\n"
                + "- enforceDelete (config): " + cfg.settings.enforceDelete + "\n"
                + "- enableLogs: " + cfg.settings.enableLogs + "\n"
                + "- logChannel/thread: <#" + cfg.logThreadId + ">\n"
                + "\n"
                + "_Tip: run `/setup setenforcedelete true` to delete invalid counts._";
    }

    private static void logCommand(SlashCommandInteractionEvent event) {
        ConsoleLog.info("Command", "Setup Command Used");
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Command - SetupListener",
                    "/setup"
                            + (event.getSubcommandName() != null ? " " + event.getSubcommandName() : "")
                            + " by userId=" + event.getUser().getId()
                            + " name=" + event.getUser().getName()
                            + " guildId=" + (event.getGuild() != null ? event.getGuild().getId() : "DM")
                            + " channelId=" + event.getChannel().getId());
        }
    }
}
