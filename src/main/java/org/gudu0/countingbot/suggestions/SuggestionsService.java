package org.gudu0.countingbot.suggestions;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.User;
import org.gudu0.countingbot.BotConfig;
import org.gudu0.countingbot.util.ConsoleLog;

public class SuggestionsService {
    private final SuggestionsStore store;

    private volatile JDA jda;

    public SuggestionsService(SuggestionsStore store) {
        this.store = store;
    }

    public void attach(JDA jda) {
        this.jda = jda;
    }

    public SuggestionEntry addSuggestion(long guildId, long authorId, String authorTag, String text) {
        long now = System.currentTimeMillis();
        SuggestionEntry entry;

        synchronized (store.lock) {
            long id = store.state().nextId++;
            entry = new SuggestionEntry(id, guildId, authorId, authorTag, text, now);
            store.state().suggestions.add(entry);
            store.markDirty();
        }

        ConsoleLog.info("Suggestions", "Add id=" + entry.id + " authorId=" + authorId + " len=" + text.length());

        dmOwner(entry);

        return entry;
    }

    private void dmOwner(SuggestionEntry e) {
        JDA j = this.jda;
        if (j == null) return;

        j.retrieveUserById(BotConfig.OWNER_ID).queue(
                user -> sendDm(user, e),
                err -> System.err.println("Failed to retrieve notify user: " + err.getMessage())
        );
    }

    private void sendDm(User user, SuggestionEntry e) {
        String msg =
                "**Suggestion #" + e.id + "**\n" +
                        "From: <@" + e.authorId + ">" + (e.authorTag != null ? " (" + e.authorTag + ")" : "") + "\n" +
                        "When: <t:" + (e.createdAtMillis / 1000) + ":F>\n" +
                        "Suggestion:\n>>> " +
                        e.text;

        user.openPrivateChannel().queue(
                pc -> pc.sendMessage(msg).queue(
                        ok -> {},
                        err -> System.err.println("DM send failed (privacy/settings): " + err.getMessage())
                ),
                err -> System.err.println("Open DM failed: " + err.getMessage())
        );
    }
}
