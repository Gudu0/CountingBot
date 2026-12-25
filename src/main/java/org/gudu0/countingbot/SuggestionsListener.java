package org.gudu0.countingbot;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.gudu0.countingbot.util.ConsoleLog;
import org.gudu0.countingbot.util.JsonStore;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** /suggest: saves the suggestion to suggestions.json and DMs it to the owner. */
public class SuggestionsListener extends ListenerAdapter {

    private final JsonStore<State> store;

    public SuggestionsListener(Path path) {
        this.store = new JsonStore<>(path, State.class, State::new, "suggestions.json");
        store.startAutoFlush(10);
    }

    // ----------------------------
    // Command
    // ----------------------------

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        if (!event.getName().equals("suggest")) return;
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("Command - " + this.getClass().getSimpleName(),
                    "/" + event.getName()
                            + " by userId=" + event.getUser().getId()
                            + " name=" + event.getUser().getName()
                            + " guildId=" + (event.getGuild() != null ? event.getGuild().getId() : "DM")
                            + " channelId=" + event.getChannel().getId());
        }

        String text = Objects.requireNonNull(event.getOption("text")).getAsString().trim();
        if (text.isEmpty()) {
            event.reply("Suggestion text can't be empty.").setEphemeral(true).queue();
            return;
        }
        if (text.length() > 1500) {
            event.reply("Keep it under 1500 characters.").setEphemeral(true).queue();
            return;
        }

        long guildId = event.getGuild() != null ? event.getGuild().getIdLong() : 0;
        User author = event.getUser();

        Entry entry = addSuggestion(guildId, author.getIdLong(), author.getName(), text);
        dmOwner(event.getJDA(), entry);

        event.reply("Submitted suggestion #" + entry.id + ". Thanks!")
                .setEphemeral(true)
                .queue();
    }

    private Entry addSuggestion(long guildId, long authorId, String authorTag, String text) {
        Entry entry;
        synchronized (store.lock) {
            State state = store.get();
            entry = new Entry(state.nextId++, guildId, authorId, authorTag, text, System.currentTimeMillis());
            state.suggestions.add(entry);
            store.markDirty();
        }
        ConsoleLog.info("Suggestions", "Add id=" + entry.id + " authorId=" + authorId + " len=" + text.length());
        return entry;
    }

    // ----------------------------
    // Owner DM
    // ----------------------------

    private static void dmOwner(JDA jda, Entry e) {
        jda.retrieveUserById(BotConfig.OWNER_ID).queue(
                user -> sendDm(user, e),
                err -> ConsoleLog.error("Suggestions", "Failed to retrieve owner: " + err.getMessage())
        );
    }

    private static void sendDm(User user, Entry e) {
        String msg =
                "**Suggestion #" + e.id + "**\n" +
                        "From: <@" + e.authorId + ">" + (e.authorTag != null ? " (" + e.authorTag + ")" : "") + "\n" +
                        "When: <t:" + (e.createdAtMillis / 1000) + ":F>\n" +
                        "Suggestion:\n>>> " +
                        e.text;

        user.openPrivateChannel().queue(
                pc -> pc.sendMessage(msg).queue(
                        ok -> {},
                        err -> ConsoleLog.error("Suggestions", "DM send failed (privacy/settings): " + err.getMessage())
                ),
                err -> ConsoleLog.error("Suggestions", "Open DM failed: " + err.getMessage())
        );
    }

    // ----------------------------
    // suggestions.json. Do not rename fields.
    // ----------------------------

    public static final class State {
        public long nextId = 1;
        @SuppressWarnings("CanBeFinal")
        public List<Entry> suggestions = new ArrayList<>();
    }

    @SuppressWarnings("unused") // Jackson uses the empty constructor and reads every field
    public static final class Entry {
        public long id;
        /** Always the bot's own server now. Kept because every saved row has it. */
        public long guildId;
        public long authorId;
        /** Username when the suggestion was sent. */
        public String authorTag;
        public String text;
        public long createdAtMillis;

        public Entry() {}

        public Entry(long id, long guildId, long authorId, String authorTag, String text, long createdAtMillis) {
            this.id = id;
            this.guildId = guildId;
            this.authorId = authorId;
            this.authorTag = authorTag;
            this.text = text;
            this.createdAtMillis = createdAtMillis;
        }
    }
}
