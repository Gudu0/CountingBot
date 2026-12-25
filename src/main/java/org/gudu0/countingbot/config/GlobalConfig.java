package org.gudu0.countingbot.config;

/**
 * Global bot config (one per bot process).
 * Stored at: data/global/config.json
 */
public class GlobalConfig {
    /** Disconnect Thread ID for logging disconnects (one ops thread for the whole bot). */
    public String disconnectThreadId = "";

    /** User who gets a DM for each /suggest. */
    public String suggestionsNotifyUserId = "0";
}
