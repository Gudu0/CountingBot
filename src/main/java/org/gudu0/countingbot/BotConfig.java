package org.gudu0.countingbot;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.gudu0.countingbot.util.ConsoleLog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Which server the bot runs in, where its files are, and the settings /setup can change.
 * <p>
 * Server and channel IDs are constants: one profile for prod, one for the test server.
 * BOT_ENV picks the profile (unset or "prod" = prod, "test" = test).
 */
public final class BotConfig {

    /** Gets a DM for each /suggest, and can post "!" messages in the counting channel. */
    public static final long OWNER_ID = 733113260496126053L;

    public static final BotConfig PROD = new BotConfig("prod",
            712304553931833385L,    // server
            1391997959557746800L,   // counting channel
            1428562709498171472L,   // log thread
            Path.of("data"));

    public static final BotConfig TEST = new BotConfig("test",
            1428165470766366733L,
            1461275135024566386L,
            1585637402741973072L,
            Path.of("data-test"));

    private static final BotConfig ACTIVE = isTestEnv(System.getenv("BOT_ENV")) ? TEST : PROD;

    public final String env;
    public final long guildId;
    public final long countingChannelId;
    public final long logThreadId;
    public final Path dataDir;

    /** Runtime settings. Defaults until {@link #load()} has run. */
    public Settings settings = new Settings();

    private final ObjectMapper om = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    // True if config.json exists but could not be read. While set, save() refuses to overwrite it.
    private boolean loadFailed = false;

    private BotConfig(String env, long guildId, long countingChannelId, long logThreadId, Path dataDir) {
        this.env = env;
        this.guildId = guildId;
        this.countingChannelId = countingChannelId;
        this.logThreadId = logThreadId;
        this.dataDir = dataDir;
    }

    /** The profile this process runs with. */
    public static BotConfig active() {
        return ACTIVE;
    }

    /** Anything other than prod/test is rejected, so a typo can't silently start a prod run. */
    private static boolean isTestEnv(String env) {
        if (env == null || env.isBlank() || env.trim().equalsIgnoreCase("prod")) return false;
        if (env.trim().equalsIgnoreCase("test")) return true;
        throw new IllegalStateException("BOT_ENV must be 'prod' or 'test', but was '" + env + "'");
    }

    // ----------------------------
    // Files
    // ----------------------------

    /** Creates the data folders if they are missing. */
    public void ensureDirs() {
        try {
            Files.createDirectories(globalFile("stats.json").getParent());
            Files.createDirectories(guildFile("state.json").getParent());
        } catch (IOException e) {
            ConsoleLog.error("BotConfig", "Failed to create data folders: " + e.getMessage(), e);
        }
    }

    /** stats, achievements, suggestions, disconnects */
    public Path globalFile(String name) {
        return dataDir.resolve("global").resolve(name);
    }

    /** config, state, goals. The folder is still named after the server id. */
    public Path guildFile(String name) {
        return dataDir.resolve("guilds").resolve(Long.toString(guildId)).resolve(name);
    }

    // ----------------------------
    // Settings
    // ----------------------------

    /** Stored in the server's config.json. Do not rename fields. */
    public static final class Settings {
        /** Not used. Kept so a jar from before Phase 2 can still read the file. */
        public String countingChannelId = "";

        /** Minimum seconds between VALID counts from the same user. */
        public int countingDelaySeconds = 2;

        /** Whether the bot should delete invalid counting messages. */
        public boolean enforceDelete = false;

        /** Not used. Kept so a jar from before Phase 2 can still read the file. */
        public String logThreadId = "";

        /** Whether the bot should send logs to the log thread. */
        public boolean enableLogs = false;
    }

    /** Reads config.json. Call once at startup, before anything uses the settings. */
    public synchronized void load() {
        settings = readOrDefaults();
        settings.countingChannelId = Long.toString(countingChannelId);
        settings.logThreadId = Long.toString(logThreadId);

        ConsoleLog.info("BotConfig", "Settings: delay=" + settings.countingDelaySeconds
                + " enforceDelete=" + settings.enforceDelete
                + " enableLogs=" + settings.enableLogs);
    }

    private Settings readOrDefaults() {
        Path path = guildFile("config.json");
        if (!Files.exists(path)) {
            ConsoleLog.warn("BotConfig", "Config missing: " + path + " (will use defaults until saved)");
            return new Settings();
        }
        try {
            Settings loaded = om.readValue(path.toFile(), Settings.class);
            if (loaded == null) throw new IOException("file contains no data");
            ConsoleLog.info("BotConfig", "Loaded config from " + path);
            return loaded;
        } catch (Exception e) {
            loadFailed = true;
            ConsoleLog.error("BotConfig", "Failed to load " + path + ". Using defaults, and changes to it"
                    + " will NOT be saved. Fix or restore it and restart. Cause: " + e.getMessage(), e);
            return new Settings();
        }
    }

    public synchronized void save() throws IOException {
        Path path = guildFile("config.json");
        if (loadFailed) {
            throw new IOException(path + " could not be read at startup, so it will not be overwritten. Fix it and restart.");
        }
        Files.createDirectories(path.getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        om.writeValue(tmp.toFile(), settings);
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("BotConfig", "Saved config to " + path);
        }
    }

    // ----------------------------
    // Safety checks
    // ----------------------------

    /** Turns enforceDelete off if the counting channel or a needed permission is missing. */
    public void check(JDA jda) {
        // If admin didn't enable deletion, nothing to enforce.
        if (!settings.enforceDelete) return;

        Guild guild = jda.getGuildById(guildId);
        if (guild == null) {
            disableEnforceDelete("Guild missing in JDA cache (bot not in guild?)");
            return;
        }

        TextChannel channel = jda.getTextChannelById(countingChannelId);
        if (channel == null) {
            disableEnforceDelete("Counting channel not found / not visible (channelId=" + countingChannelId + ")");
            return;
        }

        var self = guild.getSelfMember();

        boolean canView    = self.hasPermission(channel, Permission.VIEW_CHANNEL);
        boolean canHistory = self.hasPermission(channel, Permission.MESSAGE_HISTORY);
        boolean canManage  = self.hasPermission(channel, Permission.MESSAGE_MANAGE);

        if (!canView || !canHistory || !canManage) {
            String missing =
                    (!canView ? "VIEW_CHANNEL " : "") +
                            (!canHistory ? "MESSAGE_HISTORY " : "") +
                            (!canManage ? "MANAGE_MESSAGES " : "");
            disableEnforceDelete("Missing permissions in #" + channel.getName() + ": " + missing.trim());
            return;
        }

        ConsoleLog.info("Safety",
                "Deletion enforcement OK: guild=" + guild.getName() +
                        " channel=#" + channel.getName() +
                        " delay=" + settings.countingDelaySeconds + "s");
    }

    /** Turns enforceDelete off and saves that, so it stays off until an admin turns it back on. */
    public synchronized void disableEnforceDelete(String reason) {
        if (!settings.enforceDelete) return; // already disabled
        settings.enforceDelete = false;
        try {
            save();
            ConsoleLog.warn("Safety", "Auto-disabled enforceDelete. reason=" + reason);
        } catch (Exception e) {
            ConsoleLog.error("Safety", "Failed to save config after auto-disabling enforceDelete."
                    + " reason=" + reason + " err=" + e.getMessage(), e);
        }
    }
}
