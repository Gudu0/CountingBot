package org.gudu0.countingbot;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.events.guild.GenericGuildEvent;
import net.dv8tion.jda.api.events.interaction.GenericInteractionCreateEvent;
import net.dv8tion.jda.api.events.message.GenericMessageEvent;
import net.dv8tion.jda.api.hooks.InterfacedEventManager;
import net.dv8tion.jda.api.requests.GatewayIntent;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;

public class Main {
    public static JDA jda;
    public static void main(String[] args) throws Exception {
        BotConfig cfg = BotConfig.active();
        Log.info("Running", Paths.get(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getFileName().toString());
        Log.info("Main", "Starting Bot (env=" + cfg.env + " data=" + cfg.dataDir + " guildId=" + cfg.guildId + ")");
        cfg.ensureDirs();

        // 1) Token (env)
        String token = reqEnv("DISCORD_TOKEN");

        // 2) Settings (delay, enforceDelete, enableLogs)
        cfg.load();

        // 3) Files used by more than one class
        JsonStore<StatsListener.State> stats = new JsonStore<>(cfg.globalFile("stats.json"),
                StatsListener.State.class, StatsListener.State::new, "stats.json");
        stats.startAutoFlush(10);
        JsonStore<CountingListener.State> counting = new JsonStore<>(cfg.guildFile("state.json"),
                CountingListener.State.class, CountingListener.State::new, "state.json");
        counting.startAutoFlush(5);

        // 4) Services
        GoalsService goals = new GoalsService(cfg, cfg.guildFile("goals.json"), counting);
        Achievements achievements = new Achievements(cfg.globalFile("achievements.json"), counting, stats);
        CountingListener countingListener = new CountingListener(cfg, counting, stats, goals, achievements);

        // 5) Build JDA
        Log.info("Main", "Building JDA (MESSAGE_CONTENT enabled)");
        jda = JDABuilder.createDefault(token)
                .enableIntents(GatewayIntent.MESSAGE_CONTENT)
                // Each failed reconnect doubles the wait before the next one. The default limit is 15 minutes.
                .setMaxReconnectDelay(60)
                .setEventManager(new SingleGuildEventManager(cfg.guildId))
                .addEventListeners(
                        // Commands
                        new StatsListener(stats, counting),
                        new GoalCommandListener(cfg, goals),
                        new SuggestionsListener(cfg.globalFile("suggestions.json")),
                        new AchievementsListener(achievements),
                        new AdminListener(cfg, countingListener),
                        // Core listeners
                        countingListener,
                        new DisconnectListener(cfg.globalFile("disconnects.json"))
                )
                .build();
        Log.attach(jda); // before the ready event, which posts the disconnect message

        jda.awaitReady();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> writeShutdownMarker(cfg)));

        Log.info("Main", "JDA ready as " + jda.getSelfUser().getName());

        // 6) Attach services that need JDA
        if (Log.DEBUG) {
            Log.debug("Main", "Attaching services");
        }
        goals.attach(jda);

        // 7) Safety checks (will disable enforceDelete if perms missing)
        if (Log.DEBUG) {
            Log.debug("Main", "Running safety checks");
        }
        Guild guild = jda.getGuildById(cfg.guildId);
        if (guild == null) {
            Log.error("Main", "Bot is not in guildId=" + cfg.guildId + "; nothing to do there.");
        } else {
            cfg.check(jda);

            // 8) Register commands (only in this server)
            SlashCommands.register(guild);
        }

        Log.info("Main", "Startup complete");
        Log.info("Main", "Bot Startup Completed Successfully.");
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
            Log.error("Main", "Failed to write shutdown marker: " + e.getMessage(), e);
        }
    }

    @NotNull
    private static String reqEnv(String key) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) throw new IllegalStateException("Missing environment variable: " + key);
        return v;
    }
}
