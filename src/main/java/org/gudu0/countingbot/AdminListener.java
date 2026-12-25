package org.gudu0.countingbot;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.util.ConsoleLog;

import java.util.Objects;

/** /ping, /resync and /setup. */
public class AdminListener extends ListenerAdapter implements CommandGuards {

    private final BotConfig cfg;
    private final CountingListener counting;

    public AdminListener(BotConfig cfg, CountingListener counting) {
        this.cfg = cfg;
        this.counting = counting;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case "ping" -> handlePing(event);
            case "resync" -> handleResync(event);
            case "setup" -> handleSetup(event);
            default -> {} // another listener's command
        }
    }

    private void handlePing(SlashCommandInteractionEvent event) {
        ConsoleLog.info("Command", "Ping Command Used");
        logCommand(event);
        event.reply("Pong!").setEphemeral(true).queue();
    }

    private void handleResync(SlashCommandInteractionEvent event) {
        logCommand(event);
        if (requireGuild(event) == null) return;
        if (!requireMemberPerms(event, Permission.BAN_MEMBERS)) return;

        event.reply("Resyncing...").setEphemeral(true).queue();

        counting.resyncNow(event.getJDA(), r -> {
            if (!r.found()) {
                event.getHook().editOriginal("Resync complete: no valid count found in last 10 messages.").queue();
            } else {
                event.getHook().editOriginal(
                        "Resync complete: last valid = **" + r.number() + "** (user <@" + r.userId() + ">)."
                ).queue();
            }
        });
    }

    // ----------------------------
    // /setup: changes the settings in config.json. They take effect without a restart.
    // ----------------------------

    private void handleSetup(SlashCommandInteractionEvent event) {
        ConsoleLog.info("Command", "Setup Command Used");
        logCommand(event);
        if (requireGuild(event) == null) return;
        if (!requireAdmin(event)) {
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
}
