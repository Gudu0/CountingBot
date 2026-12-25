package org.gudu0.countingbot;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.events.guild.GenericGuildEvent;
import net.dv8tion.jda.api.events.interaction.GenericInteractionCreateEvent;
import net.dv8tion.jda.api.events.message.GenericMessageEvent;
import net.dv8tion.jda.api.hooks.InterfacedEventManager;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;
import org.gudu0.countingbot.achievements.AchievementsService;
import org.gudu0.countingbot.achievements.AchievementsStore;
import org.gudu0.countingbot.commands.*;
import org.gudu0.countingbot.counting.CountingListener;
import org.gudu0.countingbot.counting.StateStore;
import org.gudu0.countingbot.disconnects.DisconnectDailyReporter;
import org.gudu0.countingbot.disconnects.DisconnectStore;
import org.gudu0.countingbot.goals.GoalsService;
import org.gudu0.countingbot.goals.GoalsStore;
import org.gudu0.countingbot.logging.LogService;
import org.gudu0.countingbot.stats.StatsStore;
import org.gudu0.countingbot.suggestions.SuggestionsService;
import org.gudu0.countingbot.suggestions.SuggestionsStore;
import org.gudu0.countingbot.util.ConsoleLog;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.time.Instant;

public class Main {
    public static JDA jda;
    public static void main(String[] args) throws Exception {
        BotConfig cfg = BotConfig.active();
        ConsoleLog.info("Main", "Starting Bot (env=" + cfg.env + " data=" + cfg.dataDir + " guildId=" + cfg.guildId + ")");
        cfg.ensureDirs();

        // 1) Token (env)
        String token = reqEnv("DISCORD_TOKEN");

        // 2) Settings (delay, enforceDelete, enableLogs)
        cfg.load();

        // 3) Stores
        StatsStore statsStore = new StatsStore(cfg.globalFile("stats.json"));
        statsStore.startAutoFlush(10);
        SuggestionsStore suggestionsStore = new SuggestionsStore(cfg.globalFile("suggestions.json"));
        suggestionsStore.startAutoFlush(10);
        AchievementsStore achievementsStore = new AchievementsStore(cfg.globalFile("achievements.json"));
        achievementsStore.startAutoFlush(10);
        DisconnectStore disconnectStore = new DisconnectStore(cfg.globalFile("disconnects.json"));
        disconnectStore.startAutoFlush(30);
        StateStore stateStore = new StateStore(cfg.guildFile("state.json"));
        stateStore.startAutoFlush(5);
        GoalsStore goalsStore = new GoalsStore(cfg.guildFile("goals.json"));
        goalsStore.startAutoFlush(10);

        // 4) Services
        LogService logs = new LogService(cfg);
        GoalsService goals = new GoalsService(cfg, goalsStore, stateStore);
        SuggestionsService suggestionsService = new SuggestionsService(suggestionsStore);
        AchievementsService achievementsService = new AchievementsService(achievementsStore, stateStore, statsStore, logs);
        CountingListener countingListener = new CountingListener(cfg, stateStore, goalsStore, statsStore, logs, goals, achievementsService);
        DisconnectDailyReporter disconnectReporter = new DisconnectDailyReporter(cfg, disconnectStore);

        // 5) Build JDA
        ConsoleLog.info("Main", "Building JDA (MESSAGE_CONTENT enabled)");
        jda = JDABuilder.createDefault(token)
                .enableIntents(GatewayIntent.MESSAGE_CONTENT)
                .setEventManager(new SingleGuildEventManager(cfg.guildId))
                .addEventListeners(
                        // Commands
                        new PingListener(),
                        new StatsListener(statsStore),
                        new LeaderboardListener(statsStore, stateStore),
                        new CountDelayListener(cfg),
                        new ResyncListener(countingListener),
                        new GoalCommandListener(cfg, goals),
                        new SuggestCommandListener(suggestionsService),
                        new AchievementsCommandListener(achievementsService),
                        new SetupListener(cfg),
                        // Core listeners
                        countingListener,
                        disconnectReporter
                )
                .build();

        jda.awaitReady();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> writeShutdownMarker(cfg)));

        ConsoleLog.info("Main", "JDA ready as " + jda.getSelfUser().getName());

        // 6) Attach services that need JDA
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Main", "Attaching services");
        }
        logs.attach(jda);
        goals.attach(jda);
        suggestionsService.attach(jda);

        // 7) Safety checks (will disable enforceDelete if perms missing)
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Main", "Running safety checks");
        }
        Guild guild = jda.getGuildById(cfg.guildId);
        if (guild == null) {
            ConsoleLog.error("Main", "Bot is not in guildId=" + cfg.guildId + "; nothing to do there.");
        } else {
            cfg.check(jda);

            // 8) Register commands (only in this server)
            registerCommands(guild);
        }

        ConsoleLog.info("Main", "Startup complete");
        logs.logGlobal("Bot Startup Completed Successfully.");
    }

    // ----------------------------
    // Commands registration
    // ----------------------------

    private static void registerCommands(@NotNull Guild g) {
        g.updateCommands()
                .addCommands(
                        Commands.slash("ping", "Replies with pong"),
                        Commands.slash("stats", "Show counting stats (fame/shame)")
                                .addOption(OptionType.USER, "user", "User to view (defaults to you)", false),
                        Commands.slash("leaderboard", "Top fame/shame + (this guild) global streak"),
                        Commands.slash("countdelay", "Set counting cooldown delay (seconds)")
                                .addOption(OptionType.INTEGER, "seconds", "Cooldown between VALID counts", true),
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
                        Commands.slash("achievements", "View or grant achievements")
                                .addSubcommands(
                                        new SubcommandData("view", "View achievements")
                                                .addOption(OptionType.USER, "user", "User to view (defaults to you)", false),
                                        new SubcommandData("grant", "Manually grant a user an achievement (admin only)")
                                                .addOption(OptionType.USER, "user", "User to grant the achievement to", true)
                                                .addOption(OptionType.STRING, "achievement", "Achievement id", true)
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

    // ----------------------------
    // Guild filter
    // ----------------------------

    /**
     * Drops events from every guild except one before any listener sees them.
     * Events without a guild (ready, disconnect, resume, DMs) pass through.
     */
    static final class SingleGuildEventManager extends InterfacedEventManager {
        private final long allowedGuildId;

        SingleGuildEventManager(long allowedGuildId) {
            this.allowedGuildId = allowedGuildId;
        }

        @Override
        public void handle(@NotNull GenericEvent event) {
            Guild g = guildOf(event);
            if (g != null && g.getIdLong() != allowedGuildId) return;
            super.handle(event);
        }

        private static Guild guildOf(GenericEvent event) {
            if (event instanceof GenericGuildEvent e) return e.getGuild();
            if (event instanceof GenericMessageEvent e) return e.isFromGuild() ? e.getGuild() : null;
            if (event instanceof GenericInteractionCreateEvent e) return e.getGuild();
            return null;
        }
    }

    // ----------------------------
    // Utils
    // ----------------------------

    /** Proves the JVM was stopped with a graceful signal, so the stores' flush hooks were started too. */
    private static void writeShutdownMarker(BotConfig cfg) {
        try {
            Files.writeString(cfg.dataDir.resolve("last-clean-shutdown.txt"), Instant.now() + System.lineSeparator());
        } catch (Exception e) {
            ConsoleLog.error("Main", "Failed to write shutdown marker: " + e.getMessage(), e);
        }
    }

    private static void registerDebugOkMessage(Guild g){
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Main", "Guild commands updated: " + g.getName() + " (" + g.getId() + ")");
        }
    }

    @NotNull
    private static String reqEnv(String key) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) throw new IllegalStateException("Missing environment variable: " + key);
        return v;
    }
}
