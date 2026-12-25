package org.gudu0.countingbot;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import org.gudu0.countingbot.util.ConsoleLog;
import org.jetbrains.annotations.NotNull;

/** The slash commands Discord shows. Registering replaces the whole list, so removed commands disappear. */
final class SlashCommands {
    private SlashCommands() {}

    static void register(@NotNull Guild g) {
        g.updateCommands()
                .addCommands(
                        Commands.slash("ping", "Replies with pong"),
                        Commands.slash("stats", "Show counting stats (fame/shame)")
                                .addOption(OptionType.USER, "user", "User to view (defaults to you)", false),
                        Commands.slash("leaderboard", "Top fame/shame + (this guild) global streak"),
                        Commands.slash("resync", "Sync count to the counting channel history (this guild)"),
                        Commands.slash("goal", "Manage the counting goal (this guild)")
                                .addSubcommands(
                                        new SubcommandData("set", "Set a new goal")
                                                .addOption(OptionType.INTEGER, "target", "Goal target number (e.g. 2000)", true)
                                                .addOption(OptionType.STRING, "deadline", "Optional: none | in 7d | 2026-01-14", false),
                                        new SubcommandData("clear", "Clear the current goal"),
                                        new SubcommandData("view", "View the current goal")
                                ),
                        Commands.slash("suggest", "Submit a suggestion for the bot!")
                                .addOption(OptionType.STRING, "text", "Your suggestion", true),
                        Commands.slash("achievements", "View achievements")
                                .addSubcommands(
                                        new SubcommandData("view", "View achievements")
                                                .addOption(OptionType.USER, "user", "User to view (defaults to you)", false)
                                ),
                        Commands.slash("setup", "Configure this bot for this server (admin only)")
                                .addSubcommands(
                                        new SubcommandData("status", "Show current config for this server"),
                                        new SubcommandData("setdelay", "Set the cooldown delay (seconds) between VALID counts")
                                                .addOption(OptionType.INTEGER, "seconds", "Cooldown seconds (>= 0)", true),
                                        new SubcommandData("setenforcedelete", "Enable/disable deleting invalid counts")
                                                .addOption(OptionType.BOOLEAN, "enabled", "true=delete invalid counts", true),
                                        new SubcommandData("setenablelogs", "Enable/disable per-guild logging")
                                                .addOption(OptionType.BOOLEAN, "enabled", "true=send logs to log thread", true)
                                )
                )
                .queue(
                        ok -> registerDebugOkMessage(g),
                        err -> ConsoleLog.error("Main", "Failed registering commands in guildId=" + g.getId() + ": " + err.getMessage(), err)
                );
    }

    private static void registerDebugOkMessage(Guild g){
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Main", "Guild commands updated: " + g.getName() + " (" + g.getId() + ")");
        }
    }
}
