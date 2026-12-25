package org.gudu0.countingbot.commands;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.BotConfig;
import org.gudu0.countingbot.goals.GoalsService;
import org.gudu0.countingbot.util.ConsoleLog;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * /goal set|clear|view
 */
public class GoalCommandListener extends ListenerAdapter implements CommandGuards {

    private final BotConfig cfg;
    private final GoalsService goals;

    public GoalCommandListener(BotConfig cfg, GoalsService goals) {
        this.cfg = cfg;
        this.goals = goals;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!"goal".equals(event.getName())) return;

        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Command - " + getClass().getSimpleName(),
                    "/" + event.getName()
                            + (event.getSubcommandName() != null ? " " + event.getSubcommandName() : "")
                            + " by userId=" + event.getUser().getId()
                            + " name=" + event.getUser().getName()
                            + " guildId=" + (event.getGuild() != null ? event.getGuild().getId() : "DM")
                            + " channelId=" + event.getChannel().getId());
        }

        if (requireGuild(event) == null) return;

        String sub = event.getSubcommandName();
        if (sub == null) {
            event.reply("Missing subcommand. Use /goal set|clear|view")
                    .setEphemeral(true).queue();
            return;
        }

        // Admin gate (same behavior as your old version: set/clear requires BAN_MEMBERS)
        if (("set".equals(sub) || "clear".equals(sub)) && !requireMemberPerms(event, Permission.BAN_MEMBERS)) {
            ConsoleLog.warn("GoalCommand", "Denied (missing admin perm) userId=" + event.getUser().getId());
            return;
        }

        TextChannel channel = event.getJDA().getTextChannelById(cfg.countingChannelId);
        if (channel == null) {
            event.reply("I can't find the counting channel <#" + cfg.countingChannelId + ">. Check that it exists and I can see it.")
                    .setEphemeral(true).queue();
            return;
        }

        // Bot perms in the *counting* channel (not the command channel)
        if (!requireBotPerms(event, channel,
                Permission.VIEW_CHANNEL,
                Permission.MESSAGE_SEND,
                Permission.MESSAGE_EMBED_LINKS)) {
            ConsoleLog.warn("GoalCommand", "Bot missing perms in #" + channel.getName());
            return;
        }

        switch (sub) {
            case "set" -> {
                long target = Objects.requireNonNull(event.getOption("target")).getAsLong();
                if (target <= 0) {
                    event.reply("Target must be > 0.").setEphemeral(true).queue();
                    return;
                }

                String deadlineRaw = (event.getOption("deadline") != null)
                        ? Objects.requireNonNull(event.getOption("deadline")).getAsString()
                        : null;
                Long deadlineMs = parseDeadline(deadlineRaw);

                goals.setGoal(target, event.getUser().getIdLong(), deadlineMs);

                event.reply("Goal set: Reach " + target
                                + (deadlineMs != null ? " (deadline <t:" + (deadlineMs / 1000) + ":R>)" : "")
                                + ".")
                        .setEphemeral(true)
                        .queue(ok -> ConsoleLog.info("GoalCommand", "Set Worked"),
                                err -> ConsoleLog.error("GoalCommand", "Set Failed"));

                if (ConsoleLog.DEBUG) {
                    ConsoleLog.debug("Goal - Set", "target=" + target + " deadlineMs=" + deadlineMs);
                }
            }
            case "clear" -> {
                goals.clearGoal();
                event.reply("Goal cleared.").setEphemeral(true).queue();
                ConsoleLog.warn("Goal - Clear", "Cleared goal");
            }
            case "view" -> event.replyEmbeds(goals.buildGoalEmbed()).setEphemeral(true).queue();
            default -> event.reply("Unknown subcommand: " + sub).setEphemeral(true).queue();
        }
    }

    /**
     * Supported deadline formats (string option):
     * - null/empty/"none" => no deadline
     * - "in 7d", "in 12h", "in 30m", "in 45s", "in 2w"
     * - "YYYY-MM-DD" (assumes 23:59 local time)
     */
    private static Long parseDeadline(String deadline) {
        if (deadline == null) return null;
        deadline = deadline.trim();
        if (deadline.isEmpty()) return null;
        if (deadline.equalsIgnoreCase("none")) return null;

        long now = System.currentTimeMillis();

        String lower = deadline.toLowerCase();
        if (lower.startsWith("in ")) {
            String rest = lower.substring(3).trim(); // e.g. 7d
            if (rest.length() < 2) return null;

            char unit = rest.charAt(rest.length() - 1);
            String numStr = rest.substring(0, rest.length() - 1).trim();

            long n;
            try { n = Long.parseLong(numStr); }
            catch (NumberFormatException e) { return null; }

            long deltaMs = switch (unit) {
                case 's' -> n * 1000L;
                case 'm' -> n * 60_000L;
                case 'h' -> n * 3_600_000L;
                case 'd' -> n * 86_400_000L;
                case 'w' -> n * 604_800_000L;
                default -> 0L;
            };

            if (deltaMs <= 0) return null;
            return now + deltaMs;
        }

        // YYYY-MM-DD
        try {
            LocalDate d = LocalDate.parse(deadline, DateTimeFormatter.ISO_LOCAL_DATE);
            LocalDateTime dt = d.atTime(23, 59);
            return dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception ignored) {}

        return null;
    }
}
