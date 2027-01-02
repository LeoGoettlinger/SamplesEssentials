# SamplesEssentials

All-in-one essentials suite for **Paper 26.2 - 26.3**, made by **SampleCraft**.

Every plugin from the old server stack was merged into one plugin. Each former
plugin is now a toggleable **module**, grouped in categorias, with its own
config folder, and all texts live in a per-categoria language folder.

## What stays standalone

Every jar from the old stack is either merged into a module here, or listed below
with the reason it was not.

### Excluded by decision (never merged, never decompiled)

| Plugin | Reason |
| --- | --- |
| ExcellentEconomy | stays standalone - it **is** the currency (6 live balances, `CheatCoins`/`amethysts`/`amethystshards`); removing it would delete the economy. `vaultbridge` only consumes it through Vault |
| ExcellentCrates | stays standalone - 228 user crate records and per-crate reward limits live in its own database |
| Sentry | stays standalone - error reporting, no player data |
| AxInventoryRestore | stays standalone - H2 snapshot store of 1.7 MB that `inventorysave` does not replace |
| Genius-Shop / Shop | stays standalone - 690 player purchase records (`player_counts`) |
| demoralegendaryweapons | stays standalone by owner request - it ships its own items, abilities and attribute modifiers and needs no migration |
| LibertyBans | stays standalone |
| **TAB** | stays standalone (scoreboard/tablist needs its own lifecycle) |

### Merged in part

These are bigger than one module; the useful core was merged and the rest stays a
separate jar.

| Plugin | Merged into | What was left out |
| --- | --- | --- |
| EliteMobs | `elitemobs` | instanced dungeons, procedural item generation, quests, NPC guilds |
| CrazyAuctions | `auction` | category GUI, item blacklist, macro-dupe patch, per-listing permission limits and absolute full-expiry lifecycle; legacy `Full-Time`/`StoreID` metadata is archived but its lifecycle is not ported |
| FancyNpcs | `npcs` | packet-based player NPC rendering (needs packetevents); NPCs use real entities |
| EvenMoreFish | `fishing` | item/requirement/reward addons and the journal GUI |
| EssentialsX | `warps` | everything except warps stays in the jar: kits, jails, worth lists, item databases, per-user data, motd/rules |

### Covered by an equivalent module

| Old jar | Module |
| --- | --- |
| AsBounty | `bounty` |
| StarterKitV2 | `starterkit` |
| SimplePlayerFreeze | `freeze` |
| Maintenance-Paper | `maintenance` |
| OpenSit | `opensit` |
| LushRewards | `rewards` |
| SetHome_GUI | `homes` |
| ChatClear, ChatFormatter (LPC) | `chatclear`, `chatformatter` |

### Infrastructure / platform APIs

Not merged - the modules integrate with them instead: VaultUnlocked,
PlaceholderAPI, Skript, FastAsyncWorldEdit, ViaVersion/ViaBackwards,
packetevents, GrimAC, LuckPerms, CoreProtect, `nightcore`
(NightExpress' plugin core library - it exposes no commands of its own),
item-nbt-api (item serialisation API used by other plugins).

## Migrating data from the old jars

Run **`/samplese import`** once after installing. It looks for the legacy data
folders next to the plugin and converts them into the merged module formats.
The import is idempotent - existing entries are skipped, never overwritten, so it
can be re-run safely. Unreadable target YAML is reported and left untouched, and
files are only rewritten when imported data actually changed.

| Legacy folder | Read from | Written to |
| --- | --- | --- |
| `VRXClans/` (or `vrx-clans/`) | `Clans/database.db` (SQLite `vrx_clans`, `vrx_members`) | `economy/clans/clans.yml` |
| `InventorySave/` | `<id>.yml` (`inventory.contents/armors/extras`) | `general/inventorysave/inventories/<id>.yml` |
| `FancyNpcs/` | `npcs.yml` | `gameplay/npcs/npcs.yml` (only when the target is empty) |
| `AdvancedHunt/` | `database.db` (`ah_collections`, `ah_treasures`, `ah_player_found`) | `world/advancedhunt/collections.yml` + `players.yml` |
| `PvPManager/` | `database.db` (`pmr_users`) | `moderation/pvp/data/players.yml` (PvP toggle + newbie protection) |
| `UJobs/` | `storage/ujobs.db` (`ujobs_player_jobs`) | `economy/jobs/data/jobs.yml` (level + xp per job) |
| `LushRewards/` | `data.db` (`lushrewards_users*`) | `general/rewards/data/users.yml` (playtime, daily streak; raw module JSON archive) |
| `Essentials/warps/` | `*.yml` (`world-name`, x, y, z, yaw, pitch) | `world/warps/warps.yml` (copied automatically by the `warps` module on first start) |
| `LevelTools/` | `placed_blocks.db` (10.978 rows) | `gameplay/leveltools/data/placed-blocks.yml` (imported by the module on first start) |
| `CrazyAuctions/` | `data.yml` (`Items`, `OutOfTime/Cancelled`) | `economy/auction/data/auctions.yml` |

The CrazyAuctions importer converts active listings and expired/cancelled items,
preserves item payloads and maps the legacy bid state to the merged price fields.
It does **not** replay the old plugin's `Full-Time` deletion/transition scheduler:
persisted records are kept conservatively instead of being deleted because the old
plugin was offline. Unmapped scalar metadata, including `Full-Time`, `StoreID` and
expired-listing prices, is archived under `legacy-import.crazyauctions.metadata` and
reported as not ported; existing archive values are never overwritten. Existing
target entries and previous imports are skipped; the import reloads the modules so
the converted data is loaded immediately. The shipped `OLD/plugins/CrazyAuctions/data.yml`
contains empty sections, so this checkout has no legacy listings to migrate.

The LushRewards importer preserves total playtime and converts the current daily
playtime/claim window. An expired daily window starts at zero so old goals are not
paid again. The unported global-playtime module and date-based `collectedDays` are
archived under `legacy-import.lushrewards` instead of being mistaken for goal ids.
Existing target users and malformed or unsafe rows are skipped and reported.

Not imported on purpose: `SetHomeGUI` (ships configs only, no player data - the
`Essentials/userdata/*.yml` files were checked too and contain no `homes:`
section either), `Protect` (ships schematics only). `GravesX` is a special case:
its H2 store `GravesX/data/graves.data.mv.db` was checked and contains **0
graves** - only 23 leftover `BLOCK` rows referencing grave ids that no longer
exist, all with an empty `REPLACE_MATERIAL`/`REPLACE_DATA`, so there is nothing
to carry over.

### Leftover data folders without a jar

`OLD/plugins/` holds **107 data folders and 64 jars**, and the two do not line up:
plugins were added and removed over the server's life, so some folders outlive
their jar and some jars lost their folder. Every folder that has no jar behind it
was opened and inspected - the table below is the complete audit, so nothing is
silently dropped.

**Nothing in these folders is needed for the switch.** Where a folder did hold real
data, it is listed with the reason it does not carry over.

| Folder | What is in it | Why it is not imported |
| --- | --- | --- |
| `Ploter/` | 4 plots in `CB1`, all owned by `Sample_Craft`, `plot_trusted` and `plot_helpers` both **0** rows | plot model (chunk grid, `/p trust`) is not what `protect` does; no members to carry over |
| `PowerClans/` | 1 clan (`TexTra`, April 2026) | superseded by `VRXClans` (same clan, newer state: last log August 2026) |
| `ClanForge/` | schema only, every table has 0 rows | empty database |
| `UltimateTeams/` | 2 teams (`TEAM`, `Pros`), both balance 0, no warps, empty ender chests; the 58 rows in `ultimateteams_users` are a **login cache** (uuid, name, last_login), not progression | teams are empty shells, no module here |
| `ExcellentGangs/` | 4 rows in `excellentgangs_gangs`, but **all four are the same gang**: same name `DragonLords`, same owner `Jajaj09`, same level 5, same 350000 balance. Only the internal `uniqueId` differs | duplicate test rows of a gang whose owner is not in `VRXClans`; the jar is gone, so nothing reads this |
| `BattlePass/` | **9 players** in `playerdata/`, all `tier: 1`, `experience: 0`; one player has `tier_1_premium`/`tier_1_free` claimed | only tier-1 starters, zero XP; there is no battle pass module and no jar left, so the format has no destination |
| `nightcore/`, `UltimateTeams/` user tables | name/skin/login caches (142 and 58 rows) | caches, no progression |
| `AllayAC/` | 1 AutoClicker violation (`Maxfaxbax`, VL 20, **not punished**) | one log line, no ban to carry over |
| `AugmentedWeaponry/`, `CombatWeaponryPlus/`, `SPower/`, `WeaponMaster/`, `ReaperScythe/` | own weapon definitions and empty `data.yml`/cooldown files | plugin-specific item formats, no player state |
| `CelestCombat-Pro/` | `newbie_protection_data.yml` and `kill_cooldowns_data.yml`, both **empty** | empty |
| `NexusCore/`, `SModeration/`, `SimpleRevive/`, `PlayerDataSyncReloaded/`, `RexonRTP/`, `DonutRTP/`, `ItemSignature/`, `ServerIconX/`, `Discord-Linker/`, `OrbitalStrikeCanon/`, `StructureCraft/`, `RuinedStructures999/` | `config.yml` only, no player data | configuration of plugins that are not coming back |
| `AxAPI/` | 53 files of `libraries/*/cache.yml` | caches for plugins whose own data is migrated directly |
| `MagmaCore/`, `BetterStructures/`, `FreeMinecraftModels/`, `FeatherMorph/`, `Geyser-Spigot/`, `StructureCraft/` | content packs, model/entity definitions, locale files | assets, not player state |
| `.paper-remapped/`, `bStats/`, `faststats/`, `spark/`, `FancyAnalytics/` | Paper remap cache and metrics/analytics | throwaway caches |
| `floodgate/` | Bedrock bridge config | Bedrock support is provided by the server itself |

The four original entries (`Ploter`, `PowerClans`, `ClanForge`, `UltimateTeams`) were
already known; `ExcellentGangs` and `BattlePass` were added after this audit because
they were the only two remaining folders holding anything that looks like player data.


## Build & download

Everything is built by GitHub Actions - no local toolchain needed.

1. Push to any branch (or run the *Build SamplesEssentials* workflow manually).
2. Open **Actions -> Build SamplesEssentials -> latest run**.
3. Download the **SamplesEssentials-jar** artifact.

Locally: `./gradlew build` -> `build/libs/SamplesEssentials-1.0.0.jar`.

Tagging a commit (`git tag v1.0.0 && git push --tags`) also attaches the jar to
a GitHub release.

## Tests

Run the JUnit 5 suite locally with `./gradlew test`. CI runs `./gradlew build` on
pushes and pull requests; on pushes it publishes `docs/build-log.txt` with the jar.

The suite covers formula parsing and level-range validation, text and money parsing,
job progress and requirements, legacy importer number conversions, inventory hand-off
(including exact-position legacy drops), LevelTools and Rewards reward-number and
range parsing, daily reward day keys, auction browse-page/duration/storage and legacy-import parsing, finite configuration
fallbacks, and economy transaction guards.

These are unit tests, not a Paper server integration test. They do not start a
server or load a real server configuration.

### Paper console and player smoke test

The optional **paper_e2e** input on **Build SamplesEssentials** starts a
disposable real Paper 26.2 build 135 server with Java 25, installs the freshly
built plugin and runs `samplese version` and `samplese status` through the server
console. A Mineflayer 26.1 client then joins through the SHA-256-checked
ViaVersion/ViaBackwards 5.13.2 translation plugins, verifies the first-join
starter-kit inventory and runs `/samplese version` as a player. The disposable
offline bot is granted operator status only for this admin command; normal player
permissions are unchanged. Paper, Via and Node dependencies are pinned; `paper.log`
and `player.log` are uploaded as artifacts. The test server uses
`online-mode=false`; it is not a full gameplay or multi-player test.

Run it from **Actions → Build SamplesEssentials → Run workflow**, select the branch
and enable **Paper E2E**. The normal Gradle build runs first; pushes do not start a
server.

## Folder layout on the server

```
plugins/SamplesEssentials/
├── config.yml                  # settings + one toggle per module
├── lang/
│   ├── common.yml              # prefix + generic answers ("no permission", ...)
│   ├── chat/chatclear.yml      # one language file per module, per categoria
│   ├── chat/chatformatter.yml
│   ├── chat/announcements.yml
│   ├── economy/vaultbridge.yml
│   ├── general/starterkit.yml
│   ├── gameplay/...
│   ├── moderation/...
│   ├── rtp/...
│   └── world/...
├── chat/chatclear/config.yml   # one folder per module with its own config
├── chat/chatformatter/config.yml
├── ... (same categoria/module tree as lang/)
```

Add another language by creating `lang/<locale>/` mirroring the English tree;
missing keys fall back to English.

## Modules

49 modules, all toggled from `config.yml` and `/samplese toggle`.

### chat

| Module | Merged from | What it does |
| --- | --- | --- |
| `announcement` | announcement-1.4.jar | Rotating MiniMessage announcements with template |
| `chatclear` | ChatClear.jar | Clears the server chat with a reason |
| `chatformatter` | LPC - Chat Formatter.jar | LuckPerms-style chat format with prefix/suffix, groups and colours |
| `fancytags` | FancyTags-unspecified.jar | Player-head chat tags rendered through object components |

### economy

| Module | Merged from | What it does |
| --- | --- | --- |
| `auction` | CrazyAuctions-1.7.0.jar | Auction house with selling, bidding and expired items. **Partial port:** the original category GUI, item blacklist, macro-dupe patch, per-listing permission limits and absolute full-expiry lifecycle are not wired up. `/samplese import` converts legacy `Items`/`OutOfTime/Cancelled` without replaying `Full-Time` deletion; unmapped metadata is archived under `legacy-import.crazyauctions.metadata` |
| `bounty` | AsBounty-1.0.0.jar | Bounty GUI with sorting, search and Vault payouts |
| `clans` | vrx-clans-1.0.4.jar | Clans with ranks, bank, levels, diplomacy, base, clan chat and chat tags. **Partial port:** the original also had clan shop, achievements, quests, mail, profiles, applications, wars, vault, multi-home and a season reward; those config blocks are still present but not wired up |
| `jobs` | UJobs-1.0.7.jar | Jobs with per-action XP/money rewards, levels and leaderboards |
| `orders` | DonutOrders-1.9.2.jar | Buy-order market with delivery, stash, tax and expiry |
| `rankmenu` | AxRankMenu-1.17.0.jar | Rank shop GUI with weighted ranks, discounts and configurable buy actions |
| `trade` | AxTrade-1.28.2.jar | Secure player-to-player trading with items, money and XP |
| `vaultbridge` | VaultUnlocked-2.20.2.jar | Vault economy bridge with optional balance-on-join |

### gameplay

| Module | Merged from | What it does |
| --- | --- | --- |
| `afkzone` | AxAFKZone-1.13.0.jar | Cuboid AFK zones with timed, chance-based rewards and scoreboard-style HUD |
| `amethysttools` | amethysttools-1.2.1.jar | Area-mining amethyst tools that expire after a few days |
| `biggerenderchest` | BiggerEnderChest1.2.1.jar | Per-player bigger ender chests with /ec, /ecsee and selector GUI |
| `darkdrop` | DarkDrop-1.0.0(2).jar | Descending chest loot drop with good/bad outcome on open |
| `dragoneggenhancements` | DragonEggEnhancements-1.5.jar | Dragon egg powers, container/void/explosion protection and /dragoneggcoords |
| `elitemobs` | EliteMobs(1).jar | Custom bosses with levels, powers, health bars and scaled loot |
| `fishing` | EvenMoreFish-2.5.1.jar | Custom fish rarities and scheduled fishing competitions |
| `graves` | GravesX-2026.4.9.1.jar | Death graves with holograms, protection, teleport and expiry |
| `leveltools` | LevelTools-2.1.2.jar | Items gain XP/levels from mining, combat and fishing with rewards |
| `npcs` | FancyNpcs-2.12.1.jar | NPCs with click actions, glowing, interaction cooldowns and distance visibility |
| `opensit` | OpenSit-1.0.6.jar | Sit on stairs and slabs with an invisible seat entity |
| `spawnelytra` | spawnelytra-1.5.jar | Elytra gliding inside configured spawn areas with boosts |

### general

| Module | Merged from | What it does |
| --- | --- | --- |
| `inventorysave` | InventorySave-0.1.jar | Save and load player inventories by id |
| `localinventory` | LocalInventory-1.0.jar | Save, clear and restore your inventory (/sli, /lli, /ali) |
| `rewards` | LushRewards-3.3.2.jar | Daily streak rewards and day-based playtime goals with GUI. **Partial port:** date-based daily collections, the separate global-playtime module and advanced GUI templates remain unported |
| `selectors` | EssentialsXSelectors_v2.1.1.jar | Target selectors (@a, @p, @r, @s) for commands that only take player names |
| `signitem` | RHSignItem-Paper-1.21_R9.jar | Signs, locks and renames items (lore signature with signer + date) |
| `starterkit` | StarterKitV2.jar | First-join starter kit with /starterkit |

### moderation

| Module | Merged from | What it does |
| --- | --- | --- |
| `freeze` | SimplePlayerFreeze-2.3.0.jar | Freeze players, with /freezeall and /freezelist |
| `inventoryaccess` | OpenInv.jar | View and edit other players' inventories and ender chests |
| `maintenance` | Maintenance-Paper-5.1.0.jar | Maintenance mode with whitelist, timers and MOTD |
| `pvp` | PvPManager.jar | Combat tagging with punishments, PvP toggle and newbie protection |
| `stafftools` | SModeration.jar | Vanish, socialspy and staff chat |

### rtp

| Module | Merged from | What it does |
| --- | --- | --- |
| `ezrtp` | EzRTP-3.4.3.jar | Random teleport with limits, countdown, search patterns and /forcertp |
| `premiumrtp` | RexonRTP.jar | Premium random teleport with cost and own world bounds |
| `simplertp` | Simple_RTP.jar | Lightweight /tpr random teleport without cooldown |

### social

| Module | Merged from | What it does |
| --- | --- | --- |
| `friends` | FriendZ-1.1.jar | Friends, friend requests, /msf direct messages and friendship levels |

### world

| Module | Merged from | What it does |
| --- | --- | --- |
| `advancedhunt` | AdvancedHunt-4.0.4.jar | Treasure-hunt collections with place mode, particles, hints and rewards |
| `buildpaste` | BuildPastePlugin-2.02.jar | Save cuboid builds to files, share them by id and paste them back with undo |
| `chunkmanager` | ChunkManager-1.3.1.jar | World unload, chunk GC and memory diagnostics |
| `chunky` | Chunky-Bukkit-1.4.40.jar | Pre-generates chunks around a centre with progress and ETA |
| `homes` | SetHome_GUI-3.0.5.jar | Homes with GUI menu, chat prompt, limits, cooldown and /homeadmin |
| `lagfixer` | LagFixer-1.7.1.jar | Entity/redstone limits, instant leaf decay, trash disposal and ability cooldowns |
| `protect` | protect-3.4.1-all.jar | Cuboid land claims with owners, members and per-area flags |
| `smartspawner` | SmartSpawner-1.8.3.jar | Spawner editing with eggs and accelerated spawn timing |
| `warps` | EssentialsX-2.21.1.jar | Named teleport targets with /spawn, /warp, /setwarp and /delwarp |
| `xaero` | XaeroForceDisabler-1.5.jar | Forces fair-mode / disables the Xaero minimap per world |


## Commands

| Command | Purpose |
| --- | --- |
| `/samplese status` | list all modules and their state |
| `/samplese modules` | grouped overview with the original jar per module |
| `/samplese toggle <categoria/module>` | enable/disable a module at runtime |
| `/samplese reload` | reload configs, modules and language files |
| `/samplese import` | import data from the legacy plugin folders (see above) |


> Requires **Java 25** at runtime - Paper 26.x is built for Java 25 and the
> plugin targets the newest stable Paper 26.2 API build.
