# Counting Bot — Simplification Refactor Plan

Status: **Finished. Phases 0–7 are live on prod (17.3, 2026-12-26). Phase 8 was skipped.** The plan was written on 2026-09-15 at commit
`6e526fd` and re-checked against the code (`src/main/java/org/gudu0/countingbot/`) and freshly
pulled `data/` on 2026-12-24.

**Revision 2 (2026-09-17):** the owner's answers to the open questions are recorded as
decisions in §10.1 and applied throughout. Main changes: test isolation and the guild filter
move into Phase 0 (one token served both servers at the time), a new Phase 7 makes the disconnect summary
weekly, `UserStats.negCounts` is kept (live data showed 15 users with non-zero values), and
the old optional Phase 7 is now Phase 8.

**Revision 3 (2026-12-24):** re-audit. Stale counts, paths and config values are updated. The
corrections that change what you do:
- Phase 0: write the test server's config by hand (no longer needed with a separate test bot).
- Phase 0: step 2 must cover `TypedConfigStore` as well as `JsonStore`.
- Phase 1 also removes `/suggestion_response` (D13).
- Phase 2: four messages name a command that phase removes.
- §2.2: `GoalCommandListener` was missing from the target structure, so the target is 15 files.
- Phase 6: `Log` must expose the channel, because the summary has to edit its own message.
- §5: raising `RESYNC_HISTORY` doesn't prevent latching onto a wrong number.
- §7.2: the cooldown test was hitting the "same user twice" rule instead.
- The test server IDs are filled in, and `GoalsService` locking gets fixed in Phase 5 (D14).
- After the first live test: testing now uses its own Discord application and token (D1) and a
  different test server (D15). A webhook replaces the alt account (D17, §7.1).

Goal in one line: **go from 56 classes across 12 packages to ~15 classes, drop
multi-server, and make "which file do I edit?" answerable without searching.**

---

## 1. Codebase audit (what is actually there)

### 1.1 Totals

56 Java files, 3,777 lines, 12 packages. Zero tests (`src/test/` does not exist).
Build: Gradle + shadow jar, JDA 6.0.0, Jackson 2.17.2, Java 21.
Deployment: `syncStuff/pushLocal/run-push.bat` and `syncStuff/pullServer/run-sync.bat` (inside the
repo, gitignored) drive WinSCP against a remote host.

### 1.2 Per-package inventory

| Package        | Files | Lines | What it actually does                                             |
|----------------|------:|------:|-------------------------------------------------------------------|
| `commands`     |    11 |   978 | One `ListenerAdapter` per slash command, plus `CommandGuards`     |
| `counting`     |     4 |   528 | The counting game — `CountingListener` is 429 of those lines      |
| `achievements` |    13 |   506 | Catalog + unlock engine + 5 tiny types + 2 enums                  |
| `goals`        |     4 |   332 | Pinned/edited goal embed, per-guild registry                      |
| `config`       |     5 |   196 | Two live config shapes + two store impls + one dead pair          |
| root           |     2 |   318 | `Main` (232) wires everything; `SafetyChecks` (86)                |
| `disconnects`  |     3 |   253 | Daily gateway-disconnect summary message                          |
| `suggestions`  |     4 |   196 | Suggestion persistence + DM/post (2 listeners live in `commands`) |
| `util`         |     3 |   175 | `JsonStore`, `ConsoleLog`, `BotPaths`                             |
| `guild`        |     3 |   165 | `GuildManager` / `GuildContext` / `GuildJoinListener`             |
| `stats`        |     3 |    76 | Global fame/shame per user                                        |
| `logging`      |     1 |    54 | `LogService` — Discord log thread + console passthrough           |

### 1.3 The fragmentation, measured

**Suggestions — 6 classes for 2 commands and one JSON file:**
`SuggestCommandListener` (51), `SuggestResponseListener` (48), `SuggestionsService` (141),
`SuggestionsStore` (23), `SuggestionsState` (10), `SuggestionEntry` (22).

**Achievements — 13 classes:** `AchievementsService` (166), `AchievementsCatalog` (112),
`Conditions` (87), `AchievementDef` (29), `AchievementContext` (24), `UserAchievements` (22),
`AchievementsStore` (19), `AchievementsState` (13), `StatKey` (9), `GlobalKey` (7),
`AchievementGrantResult` (7), `AchievementTrigger` (6), `Condition` (5).
Six of those files are 13 lines or fewer. Four are enums in their own file.

**Store wrappers — 6 near-identical classes, 139 lines, zero logic:**
`StateStore`, `GoalsStore`, `StatsStore`, `SuggestionsStore`, `AchievementsStore`,
`DisconnectStore` each wrap `JsonStore<T>` and re-export `state()`, `markDirty()`,
`startAutoFlush()`, `tryFlush()`, `flushNow()`. Two differ slightly: `DisconnectStore` replaces
`flushNow()` with `save()` (mark dirty, then flush), and `AchievementsStore` has neither
`tryFlush()` nor `flushNow()`. Nothing outside the wrappers calls those two methods.

### 1.4 Dead and unreachable code found during the audit

Confirmed by grep across `src/`:

- `config/BotConfig.java` (35) + `config/ConfigStore.java` (73) — **108 lines, zero live
  callers.** `BotConfig` is referenced only by `ConfigStore` and by a stale Javadoc line in
  `SafetyChecks`. Superseded by `GlobalConfig` + `GuildConfig` + `TypedConfigStore`.
- `AchievementsService` has a second "legacy" constructor taking a `StateStore`, plus the
  `legacyStateStore` field and the `guilds == null` branch of `stateStoreFor()`. `Main`
  only ever calls the `GuildManager` constructor. The legacy path is unreachable.
- `Conditions.globalAtLeast()`, `allOf()`, `anyOf()` and their backing records
  `GlobalAtLeast`, `AllOf`, `AnyOf` — never called. `AchievementsCatalog` uses only
  `globalEquals`, `userStatAtLeast` and `never`.
- `GlobalKey.GLOBAL_STREAK_CURRENT` / `GLOBAL_STREAK_BEST` — no catalog entry uses them,
  so `AchievementContext.CountingSnapshot`'s two streak fields are computed on every valid
  count and never read.
- `StatKey.CORRECT`, `INCORRECT`, `CURRENT_STREAK` — no catalog entry uses them.
- `CountingListener.EVE_ID` and `BEACON_ID` — declared, never referenced.
- `CountVerifier.isCorrectNumber` — commented out.
- `UserStats.negCounts` — written nowhere, read nowhere by current code. **But it is not
  dead data:** 15 of 165 users in `stats.json` hold non-zero values left over from the
  removed decreasing-count feature. Kept (decision D9, §6.2).
- `StatsData.getOrDefault()`, `GuildManager.cachedCount()`, `GoalsService.isActive()`,
  `GoalsService.target()` — no callers.
- `AchievementTrigger.INVALID_COUNT` — `CountingListener.markIncorrect` fires it, but no catalog
  entry listens for it, so it can't unlock anything. **Kept:** the call still creates an empty
  `achievements.json` entry for the user, so removing it would change behavior.
- `SafetyChecks`'s class Javadoc advertises a `run(JDA, BotConfig, AtomicBoolean)` overload
  "kept so older code still compiles". That method no longer exists.

### 1.5 Multi-server surface (what has to come out)

| Mechanism                               | Where                                                                                                                                                                                                                                 |
|-----------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `ConcurrentHashMap<Long, GuildContext>` | `GuildManager.contexts`                                                                                                                                                                                                               |
| `ConcurrentHashMap<Long, GoalsService>` | `GuildGoalsServiceRegistry.map`                                                                                                                                                                                                       |
| Per-guild data dirs                     | `BotPaths.GUILDS_DIR`, `BotPaths.guildDir(long)`                                                                                                                                                                                      |
| Per-guild config                        | `config/GuildConfig` + one `TypedConfigStore` per guild                                                                                                                                                                               |
| `guildId` threaded through APIs         | `LogService.log(long, String)`, `AchievementsService.onTrigger/unlockById`, `CountingListener.resyncNow/accept/markIncorrect/delete/logDecision`, `SafetyChecks.runForGuild`, `AchievementContext.guildId`, `SuggestionEntry.guildId` |
| Runtime guild onboarding                | `GuildJoinListener` (51 lines)                                                                                                                                                                                                        |
| Boot-time disk scan for guilds          | `CountingListener.listGuildDirsOnDisk()` + the loop in `onReady`                                                                                                                                                                      |
| Per-guild command registration          | `Main.registerGuildCommandsAll/One`                                                                                                                                                                                                   |
| Per-guild setup commands                | `SetupListener` `setcountingchannel` / `setlogthread`                                                                                                                                                                                 |

**Reality check against the data directory:** `data/guilds/` contains exactly one folder,
`712304553931833385`. The bot was in 4 guilds at audit time and only this one had ever been
configured. The owner has since removed it from all but prod and the test server (D12).
All of the above exists to serve one server.

Note a side effect of the current design: `Main` calls `guilds.get(...)` for **every** guild the
bot is in at boot, to run the safety checks. Each call constructs a `GuildContext`, which loads a
config and starts **two** `ScheduledExecutorService` threads (`stateStore.startAutoFlush(5)`,
`goalsStore.startAutoFlush(10)`) plus two JVM shutdown hooks — even for guilds that will never
count. With two guilds (D12) that is 4 per-guild scheduler threads and 4 shutdown hooks for one
active server; it was 8 of each when the bot was in four.

### 1.6 Live configuration (the IDs become constants)

From `data/global/config.json` and `data/guilds/712304553931833385/config.json`:

```
guildId              712304553931833385
countingChannelId    1391997959557746800
logThreadId          1428562709498171472
disconnectThreadId   1428562709498171472   <- same channel as logThreadId; merged into it (D4)
enableLogs           true
enforceDelete        true
countingDelaySeconds 2                     <- was 10 at audit time; stays runtime-tunable
suggestionsThreadId  "0"                   <- never used; deleted (D4)
suggestionsNotifyUserId / hardcoded owner id  733113260496126053
```

`733113260496126053` is already hardcoded in three live places in source:
`CountingListener.onMessageReceived` (the `!`-prefix bypass),
`SuggestResponseListener` (`CommandGuards.requireUser(event, 733113260496126053L)`), and the
"please DM Gudu0" mention in `SuggestionsService.dmUserForSuggestionResponse`. (A fourth copy is
in the dead `config/BotConfig`.) Phase 1 deletes all but the first one, along with
`/suggestion_response` (D13) and the dead config class.
Hardcoding is already the de-facto pattern; this plan just makes it deliberate and central.

---

## 2. The consolidation rule

Applied uniformly, so the answer to "where does this live?" is mechanical.

> **A type gets its own file only if it meets at least one of these three tests:**
>
> 1. **Discord dispatches to it** — it is a `ListenerAdapter` registered in `Main`.
>    One listener per *feature area*, not per command.
> 2. **It owns a file on disk** — one class per JSON file under `data/`.
> 3. **Three or more unrelated callers depend on it** — genuine shared infrastructure.
>
> Everything else becomes a `static` nested type or a private method inside its owner:
> enums, records, DTOs, state POJOs, single-use helpers, condition types, and any
> "service" with exactly one caller.
>
> **Size guard:** if a merged file exceeds ~500 lines, split it along the same rule
> rather than by inventing a new abstraction layer.
>
> **Persistence rule:** persisted shapes live as `public static final class State` inside
> the class that owns them. They must be `static` and keep a no-arg constructor
> (Jackson requirement). Renaming the *class* is safe; renaming a *field* is not (§6).

Why this rule and not "one class per responsibility": with one maintainer and no tests,
the binding constraint is not testability-in-isolation, it is **recall**. A rule keyed to
things that are externally visible (a Discord command, a file on disk) means the answer to
"what do I touch?" is derivable from the symptom rather than from remembering the layering.

### 2.1 The rule applied — where else it bites

Not just suggestions and achievements:

- **`GuildGoalsServiceRegistry` (73)** — fails all three tests once there is one server.
  It exists purely to key `GoalsService` by guild id. Delete outright.
- **6 store wrappers (139)** — fail test 3 (each has one caller). Inline `JsonStore<T>`
  as a field on the owning class.
- **`goals/GoalState`, `counting/CountingState`, `disconnects/DisconnectDailyState`,
  `suggestions/SuggestionsState`, `achievements/AchievementsState`, `stats/StatsData`** —
  fail all three. Nest as `State` inside their owner.
- **`SafetyChecks` (86)** — one caller pattern, no disk, not a listener. Becomes a method.
- **`util/BotPaths` (29)** — three callers today (`Main`, `CountingListener`, `GuildContext`), but
  only `Main` is left after Phase 2. Becomes constants in `BotConfig`.
- **`PingListener` (25), `CountDelayListener` (68), `ResyncListener` (47)** — each is one
  tiny command. Under "one listener per feature area", they merge into `AdminListener`
  alongside `/setup`.
- **`StatsListener` (59) + `LeaderboardListener` (100)** — two read-only views of the same
  `stats.json`. One feature area, one listener.
- **`ConsoleLog` (45) + `LogService` (54)** — passes test 3 (3+ callers each), but they are
  two halves of one concern ("emit a log line"), and `LogService.log()` already calls
  `ConsoleLog.info()` on every call. Merge into one `Log`.
- **Kept as-is:** `JsonStore` (6 callers, real logic), `CommandGuards` (used by 3 listeners),
  `GoalCommandListener` (Discord dispatches to it), `Main`.

### 2.2 Target structure

Flat package `org.gudu0.countingbot` — with 15 files, sub-packages cost more navigation
than they save.

| File                        | Absorbs                                                                                                                                                                                                                                                      | Lines (est.) |
|-----------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------|
| `Main.java`                 | `Main` minus command registration                                                                                                                                                                                                                            | ~90          |
| `SlashCommands.java`        | the `updateCommands()` block from `Main`                                                                                                                                                                                                                     | ~80          |
| `BotConfig.java`            | `GlobalConfig`, `GuildConfig`, `TypedConfigStore`, `BotPaths`, `SafetyChecks`; deletes old `BotConfig`/`ConfigStore`                                                                                                                                         | ~150         |
| `Log.java`                  | `ConsoleLog` + `LogService`                                                                                                                                                                                                                                  | ~90          |
| `JsonStore.java`            | unchanged + §6 hardening                                                                                                                                                                                                                                     | ~105         |
| `CountingListener.java`     | `CountingListener`, `CountingState`→`State`, `CountVerifier`→private static + `Parsed` record, `StateStore`                                                                                                                                                  | ~470         |
| `GoalsService.java`         | `GoalsService`, `GoalState`→`State`, `GoalsStore`; deletes `GuildGoalsServiceRegistry`                                                                                                                                                                       | ~230         |
| `GoalCommandListener.java`  | unchanged, minus the guild lookup. Could merge into `GoalsService` (~380 lines together) if you prefer one goals file                                                                                                                                   | ~170         |
| `Achievements.java`         | `AchievementsService`, `AchievementsCatalog`, `Conditions`, `Condition`, `AchievementDef`, `AchievementContext`, `AchievementTrigger`, `AchievementGrantResult`, `StatKey`, `GlobalKey`, `UserAchievements`, `AchievementsState`, `AchievementsStore` (13→1) | ~330         |
| `AchievementsListener.java` | `AchievementsCommandListener`                                                                                                                                                                                                                                | ~110         |
| `SuggestionsListener.java`  | `SuggestCommandListener`, `SuggestResponseListener`, `SuggestionsService`, `SuggestionsStore`, `SuggestionsState`, `SuggestionEntry` (6→1)                                                                                                                   | ~230         |
| `DisconnectListener.java`   | `DisconnectDailyReporter`, `DisconnectDailyState`, `DisconnectStore`                                                                                                                                                                                         | ~200         |
| `StatsListener.java`        | `StatsListener`, `LeaderboardListener`, `StatsData`, `UserStats`, `StatsStore`                                                                                                                                                                               | ~200         |
| `AdminListener.java`        | `SetupListener`, `PingListener`, `CountDelayListener`, `ResyncListener`                                                                                                                                                                                      | ~220         |
| `CommandGuards.java`        | unchanged (minus `requireUser`, see Phase 1)                                                                                                                                                                                                                 | ~80          |

Note on `AdminListener`: `CountDelayListener` is **deleted**, not merged, because `/countdelay`
is removed (D2). Only `SetupListener`, `PingListener` and `ResyncListener` contribute code.

**56 files → 15. 12 packages → 1.** Estimated ~2,750 lines (down ~27%), almost all of the
reduction from deleted dead code, deleted per-guild plumbing, and deleted store wrappers —
not from compressing logic.

---

## 3. Removals and replacements, area by area

### 3.1 Multi-server infrastructure → two hardcoded server profiles

**Removed:** `guild/GuildManager`, `guild/GuildContext`, `guild/GuildJoinListener`,
`goals/GuildGoalsServiceRegistry`, `config/GuildConfig`, `config/GlobalConfig`,
`config/TypedConfigStore`, `SafetyChecks`, `util/BotPaths`.

**Replaced by:** one `BotConfig` holding two `static final` profiles:

```java
public final class BotConfig {
    public static final long OWNER_ID = 733113260496126053L;  // ! bypass, suggestion DMs

    public static final BotConfig PROD = new BotConfig(
        712304553931833385L,   // guild
        1391997959557746800L,  // counting channel
        1428562709498171472L,  // log thread: all logs, including disconnect summaries (D4)
        Path.of("data"));
    public static final BotConfig TEST = new BotConfig(
        1428165470766366733L,  // guild
        1461275135024566386L,  // counting channel
        1585637402741973072L,  // log thread
        Path.of("data-test"));

    public static BotConfig active();     // chosen by env var BOT_ENV, default PROD
    public Settings settings;             // the 3 values that stay runtime-tunable
    public void check(JDA jda);           // was SafetyChecks.runForGuild
}
```

There is no separate disconnect thread and no suggestions thread. `OWNER_ID` replaces the
one `733113260496126053` literal left after Phase 1 (§1.6) and `GlobalConfig.suggestionsNotifyUserId`.

`Settings` (nested, persisted) keeps only what genuinely changes at runtime:
`countingDelaySeconds`, `enforceDelete`, `enableLogs`. Channel and guild IDs become
constants — they have not changed since the file was created. (The class also carries the two
unused channel-id fields until Phase 8, purely so a rollback is a jar swap. See §8.)

**Why this is better here:** the per-guild indirection buys the ability to onboard an
unknown server at runtime. That capability has been exercised zero times in the one
configured guild's lifetime, and it costs a `GuildManager` lookup at the top of every
handler, a `ctx.` prefix on every config read, a registry keyed by guild id for goals, and
a disk scan at boot. Removing it turns `ctx.cfg.enforceDelete` into `Cfg.enforceDelete`
everywhere and deletes 165 + 73 lines of routing whose only job was returning the same
object every time.

### 3.2 Suggestions: 6 classes → 1

**Removed:** `SuggestionsService`, `SuggestionsStore`, `SuggestionsState`,
`SuggestionEntry`, `SuggestCommandListener`, `SuggestResponseListener`.

**Replaced by:** `SuggestionsListener` — one `ListenerAdapter` handling `/suggest`, with
`static final class Entry` and `static final class State` nested, a `JsonStore<State>` field, and
the existing `dmOwner` / `sendDm` as private methods. `SuggestResponseListener` is already gone
after Phase 1 (D13). `postToSuggestionsChannel` was deleted in Phase 1 (D4). `parseId` goes in
Phase 2, when `OWNER_ID` replaces the config value it parses.

**Why better:** today, changing the suggestion DM wording means locating
`SuggestionsService.sendDm` — which is not in the file for the command you invoked.
After: one file, one `Ctrl+F`. `SuggestionsService.attach(JDA)` also disappears — the
listener already has the JDA instance from the event, so the two-phase
construct-then-attach dance is unnecessary.

### 3.3 Achievements: 13 classes → 2

**Removed:** all 13 files in `achievements/` plus the unreachable legacy constructor.

**Replaced by:**
- `Achievements.java` — the engine. Nested: `enum Trigger` (was `AchievementTrigger`),
  `enum GrantResult`, `enum StatKey`, `enum GlobalKey`, `record Def`, `record Ctx`,
  `interface Cond`, `static final class UserAchievements`, `static final class State`,
  the catalog as a private `static List<Def> CATALOG`, and the surviving condition
  factories (`globalEquals`, `userStatAtLeast`, `never`) as private statics.
- `AchievementsListener.java` — `/achievements view` (Rule 1; `grant` was removed, D18).

**Why better:** adding one achievement currently means editing `AchievementsCatalog`, and
possibly `StatKey` or `GlobalKey`, and possibly `Conditions` (to add a factory) and its
backing record. That is up to four files across four editors for one row of data. After, it
is one file, and the enums sit ten lines above the switch that consumes them — which is the
arrangement you asked for.

### 3.4 Goals: 4 classes → 1

**Removed:** `GuildGoalsServiceRegistry` (deleted, not merged), `GoalsStore`, `GoalState`.
**Replaced by:** `GoalsService` with nested `State` and a `JsonStore<State>` field, plus a
plain `Log` dependency. `Main` constructs exactly one instance.

**Why better:** the lazy-creation dance (`getOrCreate`, `markDirtyIfExists`,
`markDirtyOrCreate`) exists only so that a guild without a goal never spins up a scheduler.
With one server, the distinction between "exists" and "doesn't exist yet" is gone, and
`CountingListener` loses two different ways to say "the goal might have changed".

### 3.5 Commands: 11 classes → 5

**Removed:** `PingListener`, `ResyncListener`, `SetupListener` → merged into `AdminListener`.
`CountDelayListener` → deleted along with the `/countdelay` command (D2). `/setup setdelay`
is now the only way to change the delay, gated on `MANAGE_SERVER || BAN_MEMBERS`. Everyone who
could use `/countdelay` (`BAN_MEMBERS`) can still use it. `LeaderboardListener` → merged into `StatsListener`.
`SuggestCommandListener`/`SuggestResponseListener` → §3.2.
`AchievementsCommandListener` → renamed `AchievementsListener`.

**Kept:** `CommandGuards` (3 consumers) and `GoalCommandListener`.

**Also removed:** `/setup setcountingchannel` and `/setup setlogthread` — they mutate values
that are now constants. `/setup status` stays (it is the fastest way to confirm a deployment
took). Decided in D3.

**Why better:** the current split means `/ping` costs a file, an import block and a JDA
registration line for four lines of behavior, while `/setup` and `/countdelay` — which write
the *same* `countingDelaySeconds` field — live apart and have drifted: `SetupListener` gates
on `MANAGE_SERVER || BAN_MEMBERS`, `CountDelayListener` gates on `BAN_MEMBERS` only. Merging
them makes that drift visible and forces one answer.

### 3.6 Logging + disconnects (the reason this refactor exists)

**Removed:** `util/ConsoleLog`, `logging/LogService`, `disconnects/DisconnectStore`,
`disconnects/DisconnectDailyState`.

**Replaced by:**
- `Log.java` — `Log.info/warn/error/debug` (console), `Log.discord(String)` (the log thread), and
  `Log.channel()`, which returns the log thread, or `null` when `enableLogs` is off or the thread
  isn't found. The `guildId` parameter is gone; the thread id comes from `BotConfig.active()`.
- `DisconnectListener.java` — the disconnect summary, with nested `State`. It posts and edits
  through `Log.channel()`, so it goes to the same thread as every other log line and respects
  `enableLogs` like they do (D4). `Log.discord(String)` is not enough here, because the summary has
  to keep the message id and edit that message later. Phase 6 keeps the summary daily. Phase 7 makes it weekly (D5).

**Why better, concretely:** you have wanted to rework disconnect logging for months and
could not find the entry point. Today it is spread across six places: the session events in
`DisconnectDailyReporter`, the message shape in its private `buildMessage`, the state in
`disconnects/DisconnectDailyState`, persistence in `DisconnectStore.save()` (which is
`markDirty()+flushNow()` under a different name), the channel id in `GlobalConfig`, and the
timezone in `logging/LogService.ZONE` / `TS` — which `DisconnectDailyReporter`
`static`-imports from a class it otherwise has nothing to do with. After Phase 6, the answer
is: **`DisconnectListener.java` for behavior, `Log.java` for where lines go.**

Two defects to fix while in there, both found in this audit:
- `DisconnectDailyReporter` mutates `store.state()` from both the gateway thread
  (`onSessionDisconnect`) and its own 30-second scheduler without ever taking
  `DisconnectStore.lock`. `ensureTodayMessage()` is `synchronized` on the reporter, but
  `recordDisconnect()` is not. (`GoalsService` has the same problem: it changes
  `goalsStore.state()` without `goalsStore.lock`, while `CountingListener` reads it under that
  lock. Phase 5 fixes it, D14.)
- `disconnectThreadId` and the guild's `logThreadId` are the *same channel*
  (`1428562709498171472`), reached by two independent code paths with two independent config
  fields. One channel, one path. `GlobalConfig.disconnectThreadId` is deleted.

---

## 4. Phasing and sequencing

Each phase is a separate build, a separate deploy, and independently revertable. Phases run
in order; the dependency notes say why.

| # | Phase                                                 | Depends on | Risk     |
|---|-------------------------------------------------------|------------|----------|
| 0 | Safety net + test isolation                           | —          | Low      |
| 1 | Delete dead code                                      | 0          | Low      |
| 2 | Collapse multi-server to one server                   | 1          | **High** |
| 3 | Suggestions 6→1                                       | 2          | Low      |
| 4 | Achievements 13→2                                     | 2          | Medium   |
| 5 | Goals, stats, commands consolidation                  | 2          | Medium   |
| 6 | Logging + disconnect unification (restructure only)   | 2, 5       | Medium   |
| 7 | Weekly disconnect summary (the one behavior change)   | 6          | Low      |
| 8 | Optional: flatten packages, tidy `data/`              | 3–7        | Low      |

**Why test isolation belongs in Phase 0:** a test run needs its own data folder and must never act
on the prod server, and every later phase is tested that way. Since the first live test, the test
bot also has its own token (D1), so prod never receives the test server's slash commands.

**Why Phase 2 before 3–6:** `guildId` threads through every feature's public API
(`LogService.log(guildId, …)`, `achievements.onTrigger(trigger, guildId, userId)`,
`goalsRegistry.markDirtyOrCreate(guildId)`). Consolidating a feature first and de-guilding it
second means touching each merged file twice, with the second pass changing method signatures
you just settled. De-guild first, then merge into a stable shape.

**Why Phase 6 after 5:** `Log` absorbs `ConsoleLog`, which every other class imports. Doing
it last means one mechanical import sweep instead of one per phase.

**Why Phase 7 is separate from Phase 6:** Phase 6 is a pure restructure and Phase 7 changes
behavior. If the disconnect message misbehaves after Phase 7, you know the cause is the new
weekly logic and not the merge.

### Phase 0 — Safety net + test isolation

All changes are small and go into existing files. The only listener change is `RESYNC_HISTORY`.

**Progress (2026-12-24):** steps 1–7 are done, `data-test/` is set up on the owner's PC, and the
checksums from step 8 are in `backups/sha256-2026-12-24-phase0.txt`. **Left:** local live test, the
prod screenshots in step 8, deploy, then the prod checks in §7.2.

1. **Jackson hardening.** In `JsonStore` and `TypedConfigStore`, add
   `om.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)`. **This is the
   single most important line in the plan** (§6.1).
2. **No overwrite after a bad load.** In `JsonStore.loadOrNew()`, a parse *failure* (as opposed
   to a missing file) must not silently return defaults that later get flushed over the real file.
   `TypedConfigStore.loadOrNew()` needs the same rule: after a failed load, the next `/setup`
   change would save defaults over the real config and blank the channel IDs. As built: the bot keeps
   running on defaults, logs an ERROR, and never writes that file until it is fixed and restarted.
3. **Environment selection.** `Main` reads `BOT_ENV` (unset or `prod` → prod, `test` → test).
   Any other value stops startup, so a typo can't start a prod run.
   `BotPaths.DATA` becomes `Path.of(isTest ? "data-test" : "data")`. The rest of the old
   multi-guild code doesn't need to know about the environment.
4. **Guild filter, in one place.** `Main` gives `JDABuilder` an event manager that drops
   events from any guild except the allowed one before any listener sees them:
   ```java
   .setEventManager(new InterfacedEventManager() {
       @Override public void handle(GenericEvent e) {
           Guild g = guildOf(e);   // null for session events: ready, disconnect, resume
           if (g != null && g.getIdLong() != ALLOWED_GUILD_ID) return;
           super.handle(e);
       }
   })
   ```
   `guildOf` handles `GenericGuildEvent`, `GenericMessageEvent` (only when `isFromGuild()`), and
   `GenericInteractionCreateEvent`. `registerGuildCommandsAll` also skips every guild except
   `ALLOWED_GUILD_ID`, and so does the safety-check loop in `Main`, which doesn't go through
   events. Prod uses `712304553931833385`. Test uses `1428165470766366733`.
   This replaces the per-handler `if (guildId != …) return;` guard originally planned for
   Phase 2, and it survives consolidation: in Phase 2, `ALLOWED_GUILD_ID` just becomes
   `BotConfig.active().guildId`.
5. **`RESYNC_HISTORY` 3 → 10** (D6). The `/resync` reply has "last 10 messages" written into its
   text, so it was wrong before and is right now.
6. **Clean-shutdown marker.** Add one shutdown hook in `Main` that writes a timestamp to
   `data/last-clean-shutdown.txt`. If the file updates after you press the hosting panel's Stop
   button, the JVM got a graceful signal, so the store flush hooks were started as well (§5, D11).
   Hooks run in parallel, so the marker doesn't prove that each flush finished.
7. Snapshot `data/`, taken from a fresh `run-sync.bat` pull (§6.4). `backups/archive-2026-12-24T081452Z.tar.gz`
   matches the 2026-12-24 pull; take a new one if you deploy on a later day.
8. Capture a behavior baseline on prod: run `/setup status`, `/stats`, `/leaderboard`,
   `/achievements view`, `/goal view`, and `/ping`, and screenshot each. Record `sha256` of all
   eight JSON files.

**Test-server bootstrap, done once during Phase 0:**
- Write `data-test/guilds/1428165470766366733/config.json` by hand, before the first local run:
  ```json
  {
    "countingChannelId" : "1461275135024566386",
    "countingDelaySeconds" : 2,
    "enforceDelete" : true,
    "logThreadId" : "1585637402741973072",
    "enableLogs" : true
  }
  ```
  `/setup` is safe in the test server, because those commands go only to the test bot.
  These IDs become the `BotConfig.TEST` constants in Phase 2.
- Run the Phase 0 jar locally with `BOT_ENV=test`.
- Seed `data-test/global/` with copies of **`stats.json` and `achievements.json` only** (D10):
  - **Not** `suggestions.json`. One entry belongs to another real user, and until Phase 1 removes
    `/suggestion_response`, testing that command against it would send that person a DM.
  - **Not** `config.json`. It points disconnect reports at the prod log thread.
  - **Not** `state.json`, `goals.json` or `disconnects.json`. They hold prod message IDs.

**Status 2026-12-24:** run live on the test server with the test bot. Boot, resync, deleting and
logging wrong counts, the goal message, the disconnect message and the shutdown marker work. Not yet
seen at that point: accepted counts and the prod deploy. Accepted counts from the owner and a webhook
(§7.1) were confirmed later the same day, and the Phase 0 jar went live on prod that evening.

### Phase 1 — Delete dead code and `/suggestion_response`

Delete the items in §1.4, **except `UserStats.negCounts`** (D9) and
`AchievementTrigger.INVALID_COUNT`. Specifics:
- **Remove `/suggestion_response`** (D13), the only behavior change in this phase: delete
  `SuggestResponseListener`, its listener and `Commands.slash(...)` registrations in `Main`,
  `SuggestionsService.getSuggestion` and `dmUserForSuggestionResponse`, and
  `CommandGuards.requireUser`, which has no other caller. `/suggest`, the owner DM and
  `suggestions.json` stay as they are.
- **Keep `UserStats.negCounts`.** 15 users hold non-zero historical values. Nothing reads or
  writes the field, but deleting it would erase that history for good, and keeping it costs one line.
- Delete `globalStreakCurrent`/`globalStreakBest` from `AchievementContext.CountingSnapshot`,
  plus `GlobalKey.GLOBAL_STREAK_CURRENT`/`GLOBAL_STREAK_BEST` and the matching `switch` arms in
  `Conditions.GlobalEquals.matches` (and `GlobalAtLeast`, which is deleted anyway).
- **Keep `CountingState.globalStreakCurrent`/`globalStreakBest`.** Here "global" means the whole
  channel's unbroken run, not "across servers". `/leaderboard` shows it, `markIncorrect` and
  `onMessageDelete` reset it, and it is persisted in `state.json`. Only the unused copies passed
  to achievements go away.
- Removing `StatKey.CORRECT`/`INCORRECT`/`CURRENT_STREAK` also requires deleting the matching
  arms in `Conditions.UserStatAtLeast.matches`. `UserStatsSnapshot`'s `correct`, `incorrect` and
  `currentStreak` are then unread and can go too.

Also bump `build.gradle` `version` to `11.0-PHASE1-DEADCODE` (Phase 0 already took
`10.0-REFACTOR-PHASE0`). The version string is already used as a deploy marker, and one version per phase makes it
unambiguous which jar is running during a rollback.

**Status 2026-12-24:** code done, 56 → 53 files and 337 lines removed. The Phase 0 and Phase 1 jars gave
identical achievement results on copies of the prod data, and `negCounts` survived a save. Tested
live on the test server. The owner also removed the suggestion thread posting and
`suggestionsThreadId` here (planned for Phase 2) and reformatted the suggestion DM.

### Phase 2 — Single server

1. Add `BotConfig` with `OWNER_ID`, `PROD` and `TEST` (§3.1). **Point each profile's paths at
   the files that already exist**: `data/global/stats.json`,
   `data/guilds/712304553931833385/state.json`, and the `data-test/` equivalents. No file moves
   in this phase (§6.3).
2. Delete `GuildManager`, `GuildContext`, `GuildJoinListener`, `GuildGoalsServiceRegistry`,
   `GuildConfig`, `GlobalConfig`, `TypedConfigStore`, `SafetyChecks`, `BotPaths`.
3. Redistribute `GlobalConfig`'s two remaining fields (`suggestionsThreadId` went in Phase 1):
   - `disconnectThreadId` → the profile's single log thread (D4).
   - `suggestionsNotifyUserId` → `BotConfig.OWNER_ID`, which also replaces the
     `733113260496126053L` literal in `CountingListener`. `SuggestionsService.parseId` then has no
     caller and goes too.
4. Drop the `guildId` parameter from `LogService.log`, `AchievementsService.onTrigger`,
   `AchievementsService.unlockById`, `CountingListener.resyncNow/accept/markIncorrect/
   delete/logDecision`, and `AchievementContext`.
5. Replace the `onReady` disk-scan loop in `CountingListener` with a single resync of the
   configured channel.
6. Remove `/setup setcountingchannel` and `/setup setlogthread`: both the `switch` cases in
   `SetupListener` and their `SubcommandData` entries in `Main` (D3). Four messages tell people to run
   `/setup setcountingchannel` and must be reworded: two error replies in `GoalCommandListener`, and
   the "Missing subcommand" reply and the `/setup status` tip in `SetupListener`. `README.md` also
   mentions it.
7. Switch the Phase 0 guild filter's `ALLOWED_GUILD_ID` to `BotConfig.active().guildId`.

**Status 2026-12-24:** code done, 53 → 45 files. A scripted run of 1,500 events through the Phase 1 and
Phase 2 jars, on copies of the prod data, gave identical deletes, logs and saved files. Slash commands were not covered. The
owner then tested it live on the test server: goal message edits, `/setup`, achievements, stats,
leaderboard, `/resync`, `/suggest`, counting with the webhook, and saving across a restart. One addition: `GoalsService.renderTo` clears its dirty flag before reading the
count, so a resync that finishes during the boot edit isn't missed. The rest of D14 stays in Phase 5.

**What breaks or needs cleanup as a result:**
- **The removed `/setup` subcommands disappear from Discord** when commands re-register at boot.
  That is intended.
- **`SuggestionEntry.guildId`** stays in `suggestions.json`, since existing rows have it, but it
  no longer means anything. Keep the field; do not delete it (§6.2).
- **`data/global/config.json` is no longer read**, but leave it on disk because the rollback jar
  reads it.
- **The `data/guilds/` directory** becomes a path with one meaningful entry and nothing scanning
  it. Leave it on disk; the constant points into it. Moving it is cosmetic and deferred to Phase 8.
- **`GoalsService` construction timing changes.** Today it is created lazily, normally by the boot
  resync, and attached to JDA by the registry. With one server, `Main` constructs it and attaches
  it after `awaitReady()`, the same way `LogService` is attached. On the first boot after this
  phase, verify the pinned goal message is edited, not re-created.
- **`DisconnectDailyReporter`** reads the log thread from `BotConfig` instead of `GlobalConfig`.
  It is the same channel id, so nothing visible changes.
- **No stale-command cleanup is needed.** The bot is no longer in any other guild (D12).

### Phase 3 — Suggestions 6 → 1

Mechanical, per §3.2. No persisted field names change. `SuggestionsService.attach(JDA)` and its
`volatile JDA jda` field go away. The thread-posting code was already deleted in Phase 1.

**Status 2026-12-24:** code done, 45 → 41 files. The same `/suggest` calls through the Phase 2 and Phase 3
jars, on a copy of the prod `suggestions.json`, gave identical replies, DMs and saved rows, including after
a restart, with failed DMs, and with an unreadable or missing file. Failed DMs are now logged through
`ConsoleLog` as `ERROR` lines instead of plain `System.err` text. The owner then tested `/suggest`, numbering across a restart, and counting on the test server.

### Phase 4 — Achievements 13 → 2

Per §3.3. The only real risk is the catalog. `AchievementsCatalog.all()` is the source of truth
for what `/achievements view` shows and which ids `/achievements grant` accepts, so transcribe it
verbatim: the id strings must match `achievements.json` exactly (§6.2). **Do not add definitions
for `decreasing_count_*`** (D8). Their unlock records stay in the JSON untouched.

**Status 2026-12-24:** code done, 41 → 29 files. The catalog was copied by script, and both jars list the
same 16 achievements with the same ids, text and triggers. On copies of the prod data, the Phase 3 and
Phase 4 jars gave identical unlocks for every user (3,540 checks), identical `/achievements` replies, and
identical results in the 1,500-event counting replay, saved files included. The `decreasing_count_*`
records are still there. Dropped `hidden` (never read) and `logOnUnlock` (always true) from the
definitions. The owner then tested `/achievements` and an unlock from counting on the test server.

Afterwards the owner asked to drop `/achievements grant` (D18). `grantedByAdminUserId` went with it: it was
empty for every prod user in the 2026-12-24 data, and older jars read files without it.

### Phase 5 — Goals, stats, commands

Per §3.4 and §3.5:
- **Delete `CountDelayListener`** and the `Commands.slash("countdelay", …)` registration (D2).
- **Fix `GoalsService` locking** (D14): take the store's lock wherever `setGoal`, `clearGoal`,
  `createMessage` and `renderTo` read or change goal state. Don't hold it across Discord calls;
  their callbacks run later on another thread and must take it themselves.
- Two parts of the target layout (§2.2) had no phase, so they were done here: merging the counting files
  into `CountingListener`, and moving the command list into `SlashCommands`.

**Status 2026-12-25:** code done, 29 → 18 files. `stats.json` and `state.json` are each used by several
classes, so `Main` creates those two `JsonStore`s and passes them in. `GoalsService` owns `goals.json`.
On copies of the prod data, the Phase 4 and Phase 5 jars gave identical results for 316 command calls
and the 1,500-event counting replay, saved files included. The only differences: `/countdelay` is gone, and
`/setup` without permission now uses the same "You don't have permission to use this." as other commands.

D14 also fixed two ways a second goal message could be posted: several updates at once after the
message was deleted, and any failed fetch being treated as "deleted". Now only Discord's "unknown
message" answer causes a repost; other failures are retried. A thrown permission error no longer stops the
15-second updates.

The first live test passed except for one older bug: with `enforceDelete` on, the bot treated its own new
goal message as a wrong count, deleted it, and posted another. The bot now ignores its own messages
(other bots and webhooks can still count) and quietly deletes its own "pinned a message" notice. The owner
confirmed that fix live in 15.1. The `/setup setdelay` permission check was only tested offline.

### Phase 6 — Logging + disconnects (restructure only)

Per §3.6:
- Merge `ConsoleLog` and `LogService` into `Log`.
- Fold the three disconnect classes into `DisconnectListener`.
- Move `ZONE`/`TS` from `LogService` into `Log`. `ConsoleLog` has its own private `TS` with a different
  format (milliseconds, system time zone), so rename one of them to keep console output the same.
- Fix the unsynchronized state mutation.

`DisconnectListener` posts and edits through `Log.channel()`, so the summary respects `enableLogs` (D4).
`enableLogs` is `true` in prod, so nothing visible changes.

**Set up the seams Phase 7 needs.** Put all period logic in one method, `periodKey(ZonedDateTime)`
(today it returns `LocalDate.now(zone).format(DAY_KEY)`). The header text stays inside
`buildMessage`. Phase 7 should then only need to change those two methods.

**Status 2026-12-25:** code done, 18 → 15 files, all in one package, so the flattening part of Phase 8 is done
too. The Phase 5 and Phase 6 jars gave identical results for commands, the 1,500-event counting replay and
the goal tests. Disconnects were tested with fake events on both jars: repeats, a deleted message, failed
posts, a day change, six threads at once and the real 30-second timer. Two intended differences: with
`enableLogs` off nothing is posted (disconnects are still counted), and a disconnect that happens while the
message is being posted now shows up instead of leaving it at the old number. Console lines that said
`[LogService]` now say `[Log]`. The owner tested real disconnects,
log lines and `enableLogs` on the test server. Reconnecting took 8.5 minutes, because JDA doubles the wait after each
failed try (2s, 4s, … up to 15 minutes by default). 16.1 limits the wait to 60 seconds. Tested live on 2026-12-25 with
the internet off for about 7 minutes: the bot was back within 2 minutes of it returning. It can take two waits, because
after a long outage Discord refuses to resume the old session and JDA waits once more before starting a new one.

### Phase 7 — Weekly disconnect summary (D5)

**Behavior:**
- **One message per week** instead of per day, still edited in place as disconnects accumulate.
  A week runs Monday–Sunday in `America/Los_Angeles`, the zone `LogService.ZONE` already uses.
- **Condensed to one line** instead of today's four:
  ```
  **Disconnects, week of 14/09/2026:** 7 · last 16/09 04:12 → back 16/09 04:12
  ```
  This is a starting point. The wording lives in one method and is yours to adjust.
- **Every week gets a message, even with zero disconnects** (D16). It is posted at the start of the
  week showing 0, then edited as disconnects happen. This is how the daily message already works, so
  the 30-second rollover scheduler and the `onReady` call stay; only the period changes.
- With zero disconnects the line is just the header and `0`, without the "last … → back …" part.

**Data: no schema change.** The existing `date` field keeps its `yyyy-MM-dd` format but stores
the **Monday of the current week** instead of today. `messageId`, `disconnects`,
`lastDisconnectMs` and `lastReconnectMs` keep their meaning. On the first boot after deploy, the
stored `date` will almost always be a day that isn't this week's Monday. That triggers the normal
rollover: counters reset, and a new weekly message is posted right away. The last
daily message stays in the channel as it is. If the stored date does happen to be this week's
Monday, the bot just keeps editing that message, which is also correct.

**Status 2026-12-25:** code done in 17.3, live on prod since 2026-12-26. Offline tests against 16.1 gave identical
results for commands, counting and goals. The week calculation was checked for every hour of 2026–2029, including
clock changes and new year. Small additions:
- The owner chose an embed instead of the one-line text above: rows for the week, the count and the last
  disconnect, with Discord's relative times and how long the bot was offline ("not back yet" if it still is).
  A compact layout is kept commented out in `buildMessage`. The log thread needs the Embed Links permission.
- The message is redrawn at every start, so a changed layout shows right away.
- Starting the bot after it was stopped while disconnected counts as the reconnect.
- The console now has a line when the bot returns with a new session. Before, only resumed sessions had one.
- The 15-second goal update waits while Discord is disconnected instead of failing and warning every time.

### Phase 8 — Optional cleanup (skipped)

**Skipped 2026-12-26 (owner):** a shorter path is not worth moving live data and making rollback harder.

Flattening to one package was finished in Phase 6. Optionally move `data/guilds/712304553931833385/*.json` up to `data/`.
Do this **only** with the bot stopped and a fresh snapshot in hand. It is the one phase that
touches file locations.

---

## 5. Service continuity

**Baseline fact: this bot has no hot reload.** Config edits apply live, code does not. Every
phase ends with stop, swap the jar, start. Realistic window: 10–30 seconds.

**Testing costs no prod downtime.** From Phase 0 on, test builds run on your PC while prod keeps
running, and the guild filter keeps each process out of the other's server (§7.1).

### What survives a restart, and what does not

| Thing                       | Survives?                  | Mechanism                                                          |
|-----------------------------|----------------------------|--------------------------------------------------------------------|
| Counting state              | Yes, if stopped gracefully | `state.json`, flushed every 5s + shutdown hook                     |
| Stats / achievements        | Yes, if stopped gracefully | `stats.json` / `achievements.json`, 10s + hook                     |
| Goal embed identity         | Yes                        | `goals.json.goalMessageId` — the message is *edited*, not reposted |
| Disconnect summary message  | Yes                        | `disconnects.json.messageId`                                       |
| Counts sent during downtime | **No**                     | Not received, not validated, not deleted                           |

### Stopping through the hosting panel

You stop and restart the bot with the hosting panel's **Stop** and **Restart** buttons (D11).
Panels like this typically send the process a normal termination signal and force-kill it only
if it hasn't exited after a grace period. That is typical, not verified for your host, and it
matters:

- `JsonStore.startAutoFlush` registers a JVM shutdown hook that calls `flushNow()`. On a graceful
  stop those hooks run and nothing is lost.
- On a force-kill they don't run, and you lose up to one flush interval: 5s of counting state and
  10s of stats, achievements, goals and suggestions. Disconnects and config save immediately.

**The Phase 0 marker file answers this once.** After the first Phase 0 deploy, press Stop and
check that `data/last-clean-shutdown.txt` has a fresh timestamp.
- **Fresh:** Stop is graceful, and the standing procedure is simply Stop → swap jar → Start.
- **Not fresh:** the panel is hard-killing the process. Adopt this for every deploy: wait until
  the counting channel has been idle for 30 seconds (every flush interval has passed), then Stop.

The JVM waits only for shutdown *hooks*, not for scheduler threads, so a running scheduler can't
turn a graceful Stop into a force-kill. A hook that blocks could, so keep hooks short.

### Resync after a restart

**The real continuity risk is not the outage, it is the resync after it.** On boot, `onReady`
reads the last `RESYNC_HISTORY` messages of the counting channel and takes the newest parseable
number as the current state. At the current value of 3, a burst of messages during the restart
can make it latch onto the wrong number. Or it finds nothing and resets `lastNumber` to `-1`,
which puts the channel into "init start" mode where *any* number is accepted as the next count.
Mitigations:

1. Phase 0 raises `RESYNC_HISTORY` to 10 (D6). This helps only with the "finds nothing" case. The
   resync always takes the *newest* parseable number, so a wrong number sent during downtime still
   wins at any history size.
2. Deploy during a quiet window and confirm the channel is idle first.
3. Run `/resync` right after every restart and check the number in the reply. If it is wrong, delete
   the bad message in Discord. Deleting the last accepted count triggers another resync, and also
   resets the channel streak.

### Per-phase notes

- **Phase 0:** once deployed, local test runs stop affecting prod.
- **Phase 2:** slash commands re-register, and `/setup setcountingchannel` and `setlogthread`
  disappear. Registration is queued after `awaitReady()`, so commands may lag the restart by a
  few seconds.
- **Phase 1:** `/suggestion_response` disappears when commands re-register.
- **Phase 5:** `/countdelay` disappears when commands re-register. No other command shape changes.
- **Phase 6:** no visible change at deploy.
- **Phase 7:** the first weekly message is posted at boot.
- **No phase needs more than one restart**, and none migrates data while the bot is running.
  **Phase 8** requires the bot to be **stopped**, not just restarted.

---

## 6. Data safety

Eight live files. `data/global/achievements.json` (153 users) and `data/global/stats.json`
(165 users, both as of 2026-12-24) are irreplaceable: they are the accumulated history of the server.

```
data/global/achievements.json   achievement unlocks, 153 users
data/global/stats.json          fame/shame/streaks per user
data/global/suggestions.json    nextId + entries
data/global/config.json         disconnect thread, suggestions notify (unread after Phase 2)
data/global/disconnects.json    current summary period + messageId
data/guilds/712304553931833385/{config,state,goals}.json
```

### 6.1 The critical finding: Jackson will erase a file on a schema change

This describes the jar on prod until Phase 0 is deployed. Both fixes below are in the Phase 0 code.

`JsonStore` and `TypedConfigStore` both build a bare `new ObjectMapper()`, which has
`FAIL_ON_UNKNOWN_PROPERTIES` **enabled** by default. Then `JsonStore.loadOrNew()` does:

```java
try { if (Files.exists(path)) return om.readValue(path.toFile(), type); }
catch (Exception e) { ConsoleLog.error(...); }
return defaultSupplier.get();          // <- silently starts empty
```

Suppose a persisted class loses a field, for example `SuggestionEntry.guildId` or
`GuildConfig.logThreadId`. The next boot throws on load, logs an ERROR, and **starts with an empty
object in memory**. As soon as anything changes that object, the auto-flush **overwrites the real
file with the nearly empty one.**
The error scrolls past in the console, and the first symptom is an empty leaderboard.

**Required before any field is removed (Phase 0):**

1. `om.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)` in both `JsonStore`
   and `TypedConfigStore`.
2. In both classes, distinguish a missing file (fine, use defaults) from a file that exists but can't be parsed
   (not fine). On a parse failure, either refuse to start, or set a `loadFailed` flag that makes
   `flushNow()` (and `TypedConfigStore.save()`) do nothing, so a bad read can never overwrite a good
   file.

### 6.2 What is safe and what is not

**Safe: renaming classes and packages.** Jackson writes field names, never type names.
`SuggestionsState` → `SuggestionsListener.State`, `achievements.AchievementsState` →
`Achievements.State`, and flattening packages are all invisible to the data. Nested classes must
be `static` and keep a public no-arg constructor. `SuggestionEntry` already has one alongside its
6-arg constructor; keep both.

**Safe: `Map<Long, X>` keys.** Jackson writes them as JSON strings (`"385943549331636226"`) and
reads them back as `Long`. That holds as long as the field name and declared type stay the same.

**Not safe: renaming a field.** `UserStats.correct`, `UserAchievements.unlockedAtMillis`,
`CountingState.lastNumber`, `GoalState.goalMessageId`, `SuggestionsState.nextId` and every other
persisted field name must survive this refactor **unchanged**. No phase in this plan renames one.
If a rename is ever wanted, it needs `@JsonAlias`.

**Not safe: the achievement id strings.** `achievements.json` keys unlocks by the id string from
`AchievementsCatalog` (`"streak_100"`, `"goal_winner"`, `"cause_fail"`). Phase 4 copies the
catalog into a new file, and a typo in an id silently takes that achievement away from everyone.
**Phase 4 verification:** extract the id lists from the old and new catalogs and diff them before
deploying.

**Kept on purpose, even though no code uses them:**

| Data                                                | Why it stays                                                                                             |
|-----------------------------------------------------|----------------------------------------------------------------------------------------------------------|
| `UserStats.negCounts`                               | 15 users hold non-zero history from the removed decreasing-count feature (D9)                            |
| `decreasing_count_1/10/100` unlocks                 | 15 users hold them. They already don't render, and pruning them would mean a migration script run against the most valuable file for no visible gain (D8) |
| `SuggestionEntry.guildId`                           | Present on every existing row. Removing the field is pure risk                                           |
| `CountingState.globalStreakCurrent/Best`            | Still live: the channel-wide streak shown in `/leaderboard` (D9)                                         |
| `data/global/config.json` on disk                   | Unread after Phase 2, but a rolled-back jar needs it                                                     |
| `GuildConfig` fields in `Settings` (through Phase 7) | Lets the Phase 2 rollback be just a jar swap (§8)                                                       |

### 6.3 Path handling — no file moves until Phase 8

Phases 0–7 change only which *code* resolves the paths. `BotConfig.PROD` points at the existing
locations exactly as they are, including `data/guilds/712304553931833385/`. The directory name
looks leftover after Phase 2, and that's fine. If a refactor restructures code and moves data at
the same time, you can't tell which one broke something.

### 6.4 The deploy scripts are a live hazard

`syncStuff/pushLocal/push-data.txt` runs:

```
synchronize remote "…\JavaCountingBot\data" "data" -mirror -delete
```

That pushes **local** `data/` over **prod** `data/`, mirroring and deleting. If local `data/`
holds a stale snapshot when you run it, and during this refactor it often will, **prod's
`achievements.json` and `stats.json` get overwritten with old data and any prod-only file is
deleted.** `syncStuff/pullServer/run-sync.bat` is the safe direction: prod → local, also `-mirror -delete`, so it
overwrites your local copy instead.

`data-test/` sits next to `data/`, not inside it, so neither script ever copies test data to or
from prod. `/data-test/` and `/backups/` are both in `.gitignore`, because they hold real users' data.

Rules for the duration of this refactor:
- Never run `run-push.bat` unless you explicitly mean "overwrite prod data", and only right
  after a `run-sync.bat`.
- Take the dated snapshot **from the freshly pulled copy**, not from whatever is in local `data/`.
- Deploy *code* by copying the shadow jar only. Data and code never move in the same operation.

### 6.5 Per-phase data checklist

**Before every deploy:** run `run-sync.bat`, copy `data/` to `backups/data-YYYY-MM-DD-phaseN/`,
and record the `sha256` of all eight files.

**After every deploy:**
- Confirm all eight files still parse.
- Confirm `achievements.json` and `stats.json` did not shrink.
- Confirm the six Phase 0 baseline commands give matching output.
- Spot-check that the `negCounts` and `decreasing_count_` counts are still 15 each.

---

## 7. Testing on the second server

The test server exists so that no phase from Phase 1 on runs in production first.

### 7.1 How testing works

| Process | Runs on  | `BOT_ENV` | Token             | Data dir     | Sees                |
|---------|----------|-----------|-------------------|--------------|---------------------|
| Prod    | host     | unset     | `DISCORD_TOKEN`   | `data/`      | prod server only    |
| Test    | your PC  | `test`    | test bot's token  | `data-test/` | test server only    |

- They are two Discord applications (D1). The Phase 0 guild filter still matters: it drops events
  from any other server the bot happens to be in.
- **`BOT_ENV` and the token must match.** The token decides which bot logs in; `BOT_ENV` decides
  which server and data folder it uses.
- Neither process can touch the other's files: they are on different machines, and the data
  folders have different names anyway.
- Each process registers slash commands only in its own server, so neither overwrites the other's
  command set.
- **Sanity check the first time both run together:** `/ping` in the test server gets exactly one
  "Pong!", and the prod console shows nothing. Count once in the prod channel; the local console
  shows nothing.
- Test data is separate (D10) and seeded as described in Phase 0.

**Second account: use a webhook (D17).** `CountingListener` doesn't filter out bots or webhooks, and
each webhook has its own author ID, so it counts as a separate person. In the test server: edit the
counting channel → Integrations → Webhooks → New Webhook → Copy Webhook URL. Then in PowerShell:
```powershell
$hook = "<webhook URL>"
function Send-Count($n) {
    Invoke-RestMethod -Method Post -Uri $hook -ContentType "application/json" -Body (@{ content = "$n" } | ConvertTo-Json)
}
Send-Count 41
```
- Anyone with the URL can post in that channel, so don't commit it.
- Create it only in the test server. In prod it would be able to count and would get real stats.
- A webhook can't run slash commands. The one check that needs a real second person is Phase 5's
  permission check; ask a friend to join the test server for it.
- If a later phase adds a bot filter to counting, this stops working.

### 7.2 Per-phase test checklist

Run on the test server with the test profile before the same jar touches prod.

**Every phase (regression sweep, about 5 minutes; you and the §7.1 webhook):**
1. Boot; confirm no ERROR lines and that the boot resync reports a sensible last number.
2. Count three valid numbers, alternating you and the webhook → all accepted, number advances.
3. Send a wrong number → deleted, shame incremented, channel streak reset.
4. Send the next number twice from the same account → second one deleted.
5. Send a non-number → deleted. Send `!test` from the owner account → ignored, not deleted (D7).
6. Cooldown: run `/setup setdelay 60`, then count A, B, A (you, webhook, you). The second A is
   deleted, **shame not incremented**. Set the delay back to 2. (Counting twice in a row from one
   account hits the "same user twice" rule from step 4 first, which does add shame.)
7. `/stats`, `/leaderboard`, `/achievements view` → non-empty and plausible (seeded data).
8. Stop locally with Ctrl+C; confirm JSON mtimes advanced and the shutdown marker updated;
   restart; confirm state carried over.

**Phase-specific additions:**
- *Phase 0:* corrupt a copy of `stats.json`, then of the test server's `config.json` → confirm the
  bot refuses to overwrite either. Add a junk
  field to a copy → confirm it loads. After deploying to prod, run the §7.1 sanity check. Press Stop on the
  panel and check the marker file (§5).
- *Phase 1:* `/suggestion_response` is gone from the command picker and `/suggest` still works. Diff `/achievements view` output before and after; it must be identical. Confirm
  `negCounts` values in `data-test/global/stats.json` survive a flush.
- *Phase 2:* `/setup status` reflects the constants, and its tip no longer names a removed command. `setcountingchannel` and `setlogthread` are
  gone from the command picker. The goal embed is **edited**, not reposted. `/suggest` still DMs
  the owner. Re-run the §7.1 cross-server check in both directions.
- *Phase 3:* `/suggest` → `nextId` increments, the entry is appended, and the owner DM arrives.
- *Phase 4:* diff the old and new catalog id lists (§6.2). Trigger a real unlock by counting to a
  `count_*` milestone. `/achievements grant` a known id, an already-held id, and a garbage id →
  three distinct replies. `decreasing_count_` unlocks are still present in the JSON after a flush.
- *Phase 5:* every command still responds: `/ping /stats /leaderboard /resync /setup status
  /setup setdelay /setup setenforcedelete /setup setenablelogs /goal set|clear|view /suggest
  /achievements view`. `/countdelay` is gone. `/setup setdelay` from
  a friend's account without permissions → denied.
- *Phase 6:* disable your PC's network adapter for about 30s → one disconnect message is created,
  then **edited** on the next disconnect, not duplicated. Log lines still reach the log thread and
  the console. With `/setup setenablelogs false`, a disconnect posts nothing; turn it back on.
- *Phase 7:* set `date` in `data-test/global/disconnects.json` to last week's Monday and restart →
  a new one-line weekly message showing 0 is posted at boot, and disconnects edit it. A second
  restart in the same week posts nothing new.

### 7.3 Promoting to prod

Upload the same jar and leave `BOT_ENV` unset, so it defaults to prod. Never rebuild between test
and prod; ship the exact file that passed.

---

## 8. Rollback

Rolling back **code** is cheap. Rolling back **data** is not, because the new build starts
flushing within 5–30 seconds of boot, so rollback windows are short by nature.

**Standing procedure, every phase:**
1. Keep the previous phase's shadow jar on the server as `countingbot-<version>.jar`. Versions
   come from `build.gradle`, one per phase: `11.0-PHASE1-DEADCODE`, `12.0-PHASE2-SINGLESERVER`, …
2. Keep `backups/data-YYYY-MM-DD-phaseN/` from §6.5.
3. To roll back: Stop → restore the previous jar → **restore data only if the new build wrote
   something wrong** → Start → `/resync` → check against the Phase 0 baseline.

**Abort triggers.** Stop and roll back immediately if any of these happen within 2 minutes of boot:
- a `Failed to load ...` line appears in the console (from `JsonStore` or `TypedConfigStore`);
- `/leaderboard` or `/achievements view` comes back empty or visibly shorter;
- any `data/` file shrinks noticeably compared with the snapshot;
- a second goal embed or a duplicate disconnect message is posted (meaning `goals.json` or
  `disconnects.json` lost its `messageId`). For the goal embed, check the console first: today's code
  also reposts it if Discord fails to return the old message for any reason;
- valid counts are being deleted, or invalid ones are not.

**Phase-specific notes:**
- *Phase 0:* jar swap, data untouched. **Stop any local test process first:** rolling back removes
  prod's guild filter, so a running test process would go back to double-answering commands.
- *Phase 1:* jar swap. `negCounts` is kept, so the old jar reads `stats.json` exactly as before.
- *Phase 2 is the one with a data-shaped rollback.* The old build reads
  `data/guilds/<id>/config.json` through `GuildConfig`; the new one reads the same file through
  `BotConfig.Settings`. If their field sets differ, the old build may not read back what the new
  one wrote. **Mitigation: make `Settings` contain every `GuildConfig` field** (`countingChannelId`,
  `countingDelaySeconds`, `enforceDelete`, `logThreadId`, `enableLogs`) even though the channel ids
  are now constants. That costs two unused fields and makes the rollback just a jar swap; drop them
  in Phase 8 if ever. `data/global/config.json` is left on disk for the same reason. After a
  rollback, the old jar re-registers `/setup setcountingchannel` and `setlogthread`.
- *Phases 3–6:* no persisted field changes, so rollback is a jar swap. Rolling back Phase 5 brings
  `/countdelay` back, because the old jar registers it. One exception in Phase 4: a mistyped
  achievement id is *not* corruption (the JSON keeps the unlock, it just stops showing), so fix
  forward rather than restoring data.
- *Phase 7:* jar swap, no data restore. The old jar reads `date` (a Monday), sees it isn't today,
  and rolls over to a daily message.
- *If a rollback happens more than about 60 seconds after boot,* prefer keeping the new data and
  fixing forward. Restoring an older `stats.json` or `achievements.json` throws away every count
  since the snapshot, which users would notice.

---

## 9. Non-goals

This is a **simplification pass**. Explicitly out of scope:

- **No new features.** No new commands, no new achievements, no new config options, no
  autocomplete for `/achievements grant`, no database.
- **No changes to the counting rules.** Strict parsing, the comma rules, the cooldown, "same user
  twice", delete-on-invalid, not shaming cooldown violations, the owner's `!`-prefix bypass (D7),
  and the saboteur and `goal_winner` unlocks all stay exactly as they are.
  `CountVerifier.parseStrictCount` moves but does not change.
- **No message-text changes**, except the disconnect summary in Phase 7 and the four messages in
  Phase 2 that name a removed command. Embeds, DM wording and
  log lines stay identical, so a before/after diff is a valid correctness check.
- **No multi-server support "just in case".** The test server is hardcoded, not generalized. If a
  third server ever matters, add a third constant.
- **No test framework.** No tests exist; adding JUnit is a worthwhile separate project, not a
  prerequisite. §7 stands in for it.
- **No dependency upgrades**, no Gradle restructuring, no Java version change.
- **No data migration.** Same files, same field names, same locations through Phase 7. Orphaned
  data is kept, not pruned (§6.2).

**Deliberate exceptions.** Each one either protects the refactor or was decided by you (§10.1):

| Exception                                                          | Reason                   | Phase |
|--------------------------------------------------------------------|--------------------------|-------|
| Jackson hardening + no overwrite after a bad load                  | Data safety (§6.1)       | 0     |
| `BOT_ENV`, `data-test/`, guild filter                              | Test isolation (D1)   | 0     |
| `RESYNC_HISTORY` 3 → 10                                            | Restart safety (D6)      | 0     |
| Clean-shutdown marker file                                         | Verify Stop button (D11) | 0     |
| Remove `/suggestion_response`                                      | D13                      | 1     |
| Remove `/setup setcountingchannel`, `/setup setlogthread`          | D3                       | 2     |
| Reword the four messages that name `/setup setcountingchannel`     | D3                       | 2     |
| Delete suggestions thread posting                                  | D4                       | 1     |
| Remove `/countdelay`                                               | D2                       | 5     |
| `GoalsService` locking fix                                         | Correctness (D14)        | 5     |
| Disconnect summary goes through `Log`, respects `enableLogs`       | D4                       | 6     |
| `DisconnectListener` locking fix                                   | Correctness (§3.6)       | 6     |
| Weekly one-line disconnect summary                                 | D5, D16                  | 7     |

---

## 10. Decisions and remaining questions

### 10.1 Decisions (owner's answers, 2026-09-17 unless dated)

| #   | Question                                   | Decision                                                                                                                                                                           | Applied in    |
|-----|--------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------|
| D1  | Separate test bot?                         | Yes, since 2026-12-24 (was: one shared token). Two applications, two tokens. The guild filter and `data-test/` stay. | Phase 0, §7   |
| D2  | `/countdelay` vs `/setup setdelay`         | Keep `/setup setdelay` (`MANAGE_SERVER` or `BAN_MEMBERS`). Remove `/countdelay`.                                                                                                   | Phase 5       |
| D3  | `setcountingchannel` / `setlogthread`      | Remove both. Keep `/setup status`.                                                                                                                                                 | Phase 2       |
| D4  | Suggestions thread                         | Delete `postToSuggestionsChannel` and `suggestionsThreadId`. All Discord logging, disconnect summaries included, goes to the single log thread. Owner DMs for suggestions stay.     | Phases 2, 6   |
| D5  | Disconnect rework                          | One condensed message per week instead of per day.                                                                                                                                 | Phase 7       |
| D6  | `RESYNC_HISTORY`                           | 10.                                                                                                                                                                                | Phase 0       |
| D7  | Owner `!`-prefix bypass                    | Intended. Kept unchanged.                                                                                                                                                          | —             |
| D8  | `decreasing_count_*` unlocks               | Removed on purpose; my call was to leave the records in the JSON and not restore definitions. Pruning would mean a migration script against the most valuable file for no visible gain. | Phase 4       |
| D9  | Unused achievement/stat code               | Delete `Conditions.allOf/anyOf/globalAtLeast`, unused `StatKey`/`GlobalKey` constants, and `AchievementContext`'s streak snapshot copies (no condition reads them, and re-adding is two lines). **Keep** `UserStats.negCounts` (15 users non-zero) and `CountingState.globalStreak*` (live in `/leaderboard`). | Phase 1       |
| D10 | Test data                                  | Separate `data-test/`, seeded with `stats.json` and `achievements.json` only.                                                                                                      | Phase 0       |
| D11 | How the bot is stopped                     | Hosting panel Stop/Restart. Whether that is graceful gets verified with the Phase 0 marker file.                                                                                   | Phase 0, §5   |
| D12 | Other guilds                               | Bot removed from them. Only prod and test remain, so no command cleanup is needed.                                                                                                 | —             |
| D13 | `/suggestion_response` (2026-12-24)        | Remove it. The bot is small enough for the owner to message people directly. `/suggest` stays. | Phase 1       |
| D14 | `GoalsService` locking (2026-12-24)        | Fix it. | Phase 5       |
| D15 | Test server IDs (2026-12-24)               | Guild `1428165470766366733`, counting channel `1461275135024566386`, log thread `1585637402741973072`. | Phases 0, 2   |
| D16 | Weeks with zero disconnects (2026-12-24)   | Still post a message. Weeks start on Monday, LA time. | Phase 7       |
| D17 | Second test account (2026-12-24)           | The old alt is gone. Use a webhook in the test counting channel (§7.1). | §7            |
| D18 | `/achievements grant` (2026-12-25)        | Remove it. Not needed. | Phase 4       |

### 10.2 Remaining questions

None.
