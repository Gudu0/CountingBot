package org.gudu0.countingbot.util;

import java.nio.file.Files;
import java.nio.file.Path;

public final class BotPaths {
    private BotPaths() {}

    /** True when BOT_ENV=test (local test run against the test server). Unset means prod. */
    public static final boolean TEST = isTestEnv(System.getenv("BOT_ENV"));

    // Root data dir. Test runs never touch prod data.
    public static final Path DATA = Path.of(TEST ? "data-test" : "data");

    // New structure
    public static final Path GLOBAL_DIR = DATA.resolve("global");
    public static final Path GUILDS_DIR = DATA.resolve("guilds");

    /** Anything other than prod/test is rejected, so a typo can't silently start a prod run. */
    static boolean isTestEnv(String env) {
        if (env == null || env.isBlank() || env.trim().equalsIgnoreCase("prod")) return false;
        if (env.trim().equalsIgnoreCase("test")) return true;
        throw new IllegalStateException("BOT_ENV must be 'prod' or 'test', but was '" + env + "'");
    }

    public static Path guildDir(long guildId) {
        return GUILDS_DIR.resolve(Long.toString(guildId));
    }

    public static void ensureBaseDirs() {
        try {
            Files.createDirectories(GLOBAL_DIR);
            Files.createDirectories(GUILDS_DIR);
            ConsoleLog.info("BotPaths", "Ensured data dirs: " + GLOBAL_DIR + " and " + GUILDS_DIR);
        } catch (Exception e) {
            ConsoleLog.error("BotPaths", "Failed to create base data dirs: " + e.getMessage(), e);
        }
    }
}
