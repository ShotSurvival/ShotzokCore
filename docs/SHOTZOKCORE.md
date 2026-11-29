# ShotzokCore Operator And Developer Guide

ShotzokCore is the combined Paper plugin written for the ShotSurvival Minecraft server, which closed on 25 October 2026; the code is now published as open source. One JAR owns the internal Money ledger, secure Sell flow, server menu, settings, homes, spawn, levels, sell-earnings Challenges, leaderboards, keyshop, profiles, rules, links, ranks, TPA, personal AFK rewards, Free Keys campaigns, PvP rewards, event presets and kits, regional double jump, reports, broadcasts, maintenance, moderation, administration, purchase notifications, RTP portals, and pause-menu integration. Daily Quests and the old item/kill/mining Challenge collector model are archived and no longer active.

The target platform is Paper/Purpur `26.1` to `26.3` on Java `25`. The build compiles against the oldest, 26.1.2, so newer API cannot creep in; the Java source targets Java `25` bytecode. ShotSurvival itself ran on 1.21.11, and ShotzokCore 1.0.1 is the last release for that version. Minecraft numbers releases by year since 26.1, so 26.x directly follows 1.21.11. Newer supported Java clients receive Paper dialogs and vanilla Quick Actions; older, Bedrock, or unsupported clients receive chest-menu fallbacks where implemented.

The economy work was built in numbered phases (Phase 1 to Phase 8). Section names keep those phase numbers because the schema and config versions refer to them.

## Contents

- [Architecture](#architecture)
- [Economy Overhaul Phases 1-8](#economy-overhaul-phases-1-8) (Money, Sell, Auction House, Worth, economy operations)
- [Build And Deploy](#build-and-deploy)
- [Local Test Server](#local-test-server)
- [Configuration And Migration](#configuration-and-migration)
- [Player-Facing Commands](#player-facing-commands)
- [Admin Commands](#admin-commands)
- [Main Menu, Pause Screen And Context Navigation](#main-menu-pause-screen-and-context-navigation)
- [Settings](#settings)
- [Homes](#homes) and [Spawn](#spawn)
- [TPA](#tpa)
- [Random Teleport And RTP Portals](#random-teleport-and-rtp-portals) (including underground anti-ESP)
- [Regional Double Jump](#regional-double-jump)
- [AFK Rewards](#afk-rewards)
- [Free Keys Campaigns](#free-keys-campaigns)
- [Staff Vanish](#staff-vanish)
- [Event Builder And Pre-Game Lobby](#event-builder-and-pre-game-lobby)
- [Advancement And Challenge Key Rewards](#advancement-and-challenge-key-rewards)
- [Sell-Earnings Daily Challenges](#sell-earnings-daily-challenges)
- [Player Data Storage](#player-data-storage)
- [Leaderboards](#leaderboards) and [Ranks](#ranks)
- [Bank, Physical Cash And Dupe Review](#bank-physical-cash-and-dupe-review)
- [Money Shop](#money-shop)
- [Keyshop](#keyshop)
- [PvP Kill Rewards](#pvp-kill-rewards)
- [Bounties](#bounties)
- [Discord Bot](#discord-bot)
- [Reports And Bugs](#reports-and-bugs)
- [Profile](#profile) and [Rules](#rules)
- [Update Book (What's New)](#update-book-whats-new)
- [Analytics](#analytics)
- [Store, Discord And Website](#store-discord-and-website)
- [Broadcasts](#broadcasts) and [Maintenance](#maintenance)
- [Mod Panel](#mod-panel)
- [Admin Panel](#admin-panel)
- [TAB Integration](#tab-integration)
- [Suggested Default Permissions](#suggested-default-permissions)
- [Troubleshooting](#troubleshooting)
- [Production Checklist](#production-checklist)

## Architecture

`shotzok-core` is the only active Gradle plugin module. Each feature is implemented as an internal module under `com.shotzok` and is enabled, routed, reloaded, and disabled by `ShotzokCorePlugin`.

Important design rules:

- Commands are registered through Paper's command lifecycle. Adding or removing a command requires a full restart.
- `com.shotzok.core.CoreCommands` is the one table of every registered command
  and alias. `ShotzokCorePlugin` registers from it, and the case-insensitive
  router that rewrites `/BAL` to `/bal` before Paper's case-sensitive dispatcher
  sees it is derived from the same table. The router used to be a second
  hand-kept list and missed `bal`, `auction`, `tpadeny` and `tpcancel`; add a
  command or alias to the table only.
- Player-facing menus prefer Paper dialogs when the client protocol supports them and fall back to chest inventories where configured.
- Context markers such as `__menu`, `__level`, and internal return targets are used only for navigation. They make Back/Escape return to the menu that opened the page.
- Config files live separately per feature. Startup migration copies new safe defaults, performs known legacy migrations, and creates backups before changing existing YAML.
- Owner-managed lists such as menu entries, keyshop products, report categories, and reward definitions are not blindly restored after an owner deletes them. Throughout this guide, "owner" means whoever runs the server and edits its config files, and a "live" file is the copy under `plugins/ShotzokCore/` on that server (as opposed to the bundled default in the JAR).
- Existing premium-key actions use ExcellentEconomy's `keys` currency. The new `$` Money ledger is internal to ShotzokCore and never routes through ExcellentEconomy or Vault.
- Persistent progression is cached in memory and written atomically. A normal server stop flushes pending state.
- Security-sensitive systems fail closed: an unavailable economy, invalid production identity, unsafe teleport, or failed persistence operation does not award/charge blindly.

Main source areas:

| Package | Responsibility |
| --- | --- |
| `core` | Plugin lifecycle, spawn, links, guide, profile, rules, maintenance, RTP |
| `advancementxp` | Retired progression data compatibility plus crash-safe Advancement/Challenge Key delivery receipts |
| `challenges` | Sell-receipt consumer, daily selections, exact-cent progress, claims, pinning and Challenge SQLite |
| `settings` | Player preferences, dialogs, scoreboard lines, mob policies |
| `homes` | Home storage, menus, warmups and cooldowns |
| `tpa` | Requests, confirmations, safety checks, key charging |
| `afk` | AFK areas and independent per-account Keys rewards |
| `keyshop` | Purchases, cosmetics, equipment and LuckPerms metadata |
| `killrewards` | PvP key rewards and pair-based anti-farming |
| `events` | Event presets, kits, temporary worlds, join state, and inventory recovery |
| `doublejump` | WorldEdit-created jump regions, rank tiers, flight trigger and effects |
| `reports` | Player reports, bug submissions, staff workflow and webhooks |
| `broadcast`, `modpanel`, `adminpanel` | Staff-facing operational tools |
| `pausemenu`, `ranks` | Quick Actions/pause integration and rank menus |
| `updatebook` | The `/whatsnew` update book shown on join, its policy and read state |
| `economy.money` | Internal exact-cents Money API, authority guard, SQLite ledger, migrations, integrity and recovery reports |
| `economy.sell` | Strict price catalogue, native chest Sell GUI, durable session/escrow recovery, completed receipts and packet-only worth projection |
| `economy.auction` | SQLite-authoritative listings/purchases/deliveries plus bounded public browse/search/Yours presentation |
| `economy.player`, `economy.operations`, `economy.presentation` | `/balance`, `/pay`, `/paytoggle`; staff Money/Auction operations; read-only Money snapshots for leaderboards, TAB and profiles |
| `economy.worth`, `economy.shop`, `economy.bank` | `/worth` catalogue; Money Shop; Bank, physical cash, bank tax and dupe review |
| `bounty` | Money bounties held in a ledger escrow account |
| `freekeys` | Free Keys campaigns and claim reservations |
| `vanish` | Persistent staff vanish, vanish abilities and staff heads |
| `visibility` | Underground anti-ESP (packet terrain masking, entity hiding, view cap) |
| `discord` | Optional embedded Discord bot (JDA) |
| `analytics` | Staff analytics database, dashboard and scheduled reports |

## Economy Overhaul Phases 1-8

Phase 1 installed the internal Money foundation. Phase 2 moved Money out of ExcellentEconomy (the currency cutover below) and added the central price catalogue, `/sell`, server-process-crash-recoverable item escrow, a trusted completed-sell receipt/outbox, and optional packet-only item-worth projection. Phase 3 consumes that outbox to drive exact-cent sell-earnings Challenges, adds recoverable exactly-once AdvancementXP claims, removes Daily Quests from active product/runtime surfaces, and makes routine `/sell` feedback action-bar-first. Phase 4 adds the narrow player-facing `/balance`, `/money`, `/pay`, and `/paytoggle` layer. Phase 5 adds the Auction House persistence, escrow, public browse/search and recovery product. Phase 6 unifies `/rtp` and RTP portals behind one durable request/cooldown engine. Phase 7 adds bounded, audited Money operations and Auction moderation/recovery visibility. Phase 8 integrates authoritative Money snapshots into leaderboards, TAB, `/profile`, and the category-first Settings experience.

### Currency authority boundary

| Currency | Sole authority | Storage | Current behavior |
| --- | --- | --- | --- |
| `money` / `$` | ShotzokCore | `plugins/ShotzokCore/data/economy/money.db` | Exact signed 64-bit cents in a double-entry ledger; every player starts at `$0.00`; secure Sell may credit and Phase 4 may atomically transfer existing Money between players |
| `keys` | ExcellentEconomy | Existing ExcellentEconomy storage | Unchanged; Keyshop, levels, Free Keys, AFK rewards, TPA costs, PvP rewards and current key placeholders continue using `keys` |

There is no automatic import, reset, overwrite, or deletion of an ExcellentEconomy balance. Old ExcellentEconomy `money` values are deliberately treated as dormant legacy data after cutover. A conversion would require a separate offline, one-time import design; none exists.

Before the cutover, the ExcellentEconomy `2.8.0` setup on the original server exposed a second spendable Money authority in four ways:

- `currencies/money.yml` loads currency ID `money`, database column `money`, and command alias `/money`.
- `ExcellentEconomyAPI` exposes that loaded currency directly for balance, deposit and withdrawal operations.
- `Integration.Vault.Enabled: true` and `Integration.Vault.EconomyCurrency: money` select it as the Vault economy.
- ExcellentEconomy's selected economy implementation registers a primary Vault `Economy` service at high service priority.

The pre-cutover folder also contained `currencies/coins.yml`. Because ExcellentEconomy is reserved for `keys` after this overhaul, the authority guard treats every loaded non-`keys` ExcellentEconomy currency as a conflict, not just a file named `money.yml`.

After Paper publishes its first completed command dispatcher, ShotzokCore inspects the live ExcellentEconomy API currency registry, ExcellentEconomy's strict Vault config, Bukkit's Vault/Vault2 Economy services, Bukkit's legacy command map, and Paper's Brigadier dispatcher. Pre-dispatcher plugin events cannot prematurely latch the expected incomplete snapshot. The inspection repeats every five seconds; later plugin/service registry changes and Paper command rebuilds trigger immediate rechecks. ExcellentEconomy's `config.yml` is re-parsed only when its last-modified time or size changes, or at least once a minute; otherwise the previous parse (and any setting failures it found) is reused. A missing or unparseable file is never cached and is re-checked every time. Phase 4 permits only ShotzokCore's paired public `/money` and `shotzokcore:money` routes. Any external or unresolved owner, including another `/plugin:money` namespace, conflicts. An inconclusive or unexpectedly failed inspection is unsafe. Once any conflict is observed, the guard latches for the process lifetime; a later config or service change cannot re-enable Money without a full restart.

ExcellentEconomy is considered keys-only only when its sole loaded currency is ID `keys`, uses database column `keys`, exposes only the `keys` command alias, retains the `Keys` name/prefix, and has no Money/dollar presentation. Storage schema initialization and integrity checking are allowed while routing is blocked, but balance reads and every ledger mutation return an unavailable/routing-conflict result. Permit-bound startup publication, transaction commits, and result authorization are linearized with authority updates; user callbacks are dispatched separately so they cannot hold the authority gate or database worker.

### SQLite ledger and Sell saga

Schema version `1` introduced ten `STRICT` Money tables:

| Table | Purpose |
| --- | --- |
| `money_schema_migrations` | Contiguous migration versions, names, SHA-256 checksums and timestamps |
| `money_accounts` | Stable player UUID and declared system-account identities, policies and block state |
| `money_balance_projection` | Rebuildable current balance, revision and last operation per account |
| `money_transactions` | One immutable canonical request and terminal result per idempotency UUID |
| `money_transaction_requests` | Ordered debit/credit request postings used to verify the canonical payload |
| `money_transaction_metadata` | Bounded, normalized, non-secret structured context |
| `money_ledger_entries` | Append-only signed deltas and balance-after values |
| `money_transaction_attempts` | Initial, repeated and conflicting submissions with payload hash/result |
| `money_audit_metadata` | Database identity, `ShotzokCore:money` authority and fixed zero start balance |
| `money_integrity_history` | Append-only startup/reconciliation summaries |

Phase 2 applies additive, backup-protected schema version `2` in the same
`money.db`. Keeping the saga and Money posting on one serialized SQLite
connection lets the final credit, receipt, outbox and `COMPLETED` transition
commit atomically:

| Table | Purpose |
| --- | --- |
| `sell_sagas` | Immutable sale/receipt/event/Money IDs, owner, catalogue and item hashes, totals, state, revision and recovery timestamps |
| `sell_escrow_items` | Lossless versioned Paper item bytes, exact source/display slots, hashes, quantities and snapshotted unit/subtotals |
| `sell_saga_transitions` | Append-only legal state transitions and playerdata-barrier proofs |
| `sell_saga_attempts` | Canonical prepare, exact replay and conflicting-idempotency audit attempts |
| `sell_receipts` | Immutable completed-sell receipt linked to the exact posted `SELL` Money operation |
| `sell_outbox` | Ordered durable event envelopes for later replay by sequence |

Phase 5A applies additive schema version `3` in the same authoritative
`money.db`, allowing the exact buyer debit, seller credit, listing sale and
buyer delivery intent to share one SQLite commit:

| Table | Purpose |
| --- | --- |
| `auction_listings` | Immutable seller, exact price, serialization/server data versions, item bytes/hash, absolute expiry, state and revision |
| `auction_listing_transitions` | Append-only legal lifecycle transitions and escrow/item proofs |
| `auction_purchase_attempts` | Purchase operation UUID, immutable payload hash and terminal result audit |
| `auction_deliveries` | Durable buyer delivery or seller-return claim, lease and playerdata proof |
| `auction_seller_notifications` | Durable offline-safe sale notification/history metadata and exact proceeds |

Phase 7 applies additive schema version `4`. It adds only
`auction_moderation_attempts`: an append-only record of the stable moderation
operation UUID, listing/revision precondition, bounded actor identity and
reason, canonical payload SHA-256, result and timestamp. Existing Money admin
adjustments require no new balance table: they are ordinary immutable
double-entry `ADMIN_ADJUSTMENT` transactions using the existing
`admin_adjustments` system account and bounded transaction metadata. Startup
reconciliation cross-checks every applied admin Auction cancellation against
its `ACTIVE -> CANCELLED` transition, proof hash and seller-return delivery.
Migration from version 3 creates and verifies a protected online backup before
the transactional schema commit.

The explicit state machine is `PREPARED -> ESCROWED -> COMPLETED` for a
successful sale. A rejected Money settlement takes
`ESCROWED -> RETURN_PENDING -> RETURNED`. A sale can instead become
`CANCELLED` before escrow or `MANUAL_HOLD` when playerdata/item state is
ambiguous. SQLite triggers reject skipped revisions, illegal edges, forged
barrier proofs, terminal mutation, incomplete receipts and outbox rows without
the exact posted Money proof.

Every posted transaction has at least two unique account postings, strictly positive amounts, equal total debits and credits, and a zero signed sum. Player balances can never become negative. System policies are explicit:

- `sell_source`: source-only; may be zero or negative.
- `auction_tax_sink`: dormant schema-v1 sink primitive only. The auction design has no tax and no listing fee. Live validation rejects both `AUCTION_TAX` requests and settlement postings to this account; historical decoding remains only so integrity checks can understand any compatible schema-v1 row.
- `admin_adjustments`: bidirectional.
- `recovery_compensation`: bidirectional.

The public value type accepts only unsigned plain decimal text with at most two decimal places. It rejects signs, whitespace, grouping separators, scientific notation, NaN/infinity, ambiguous extra decimals and overflow. The hard representable ceiling is `9,000,000,000,000,000` cents (`$90,000,000,000,000.00`); lower owner-configured balance and transaction limits apply at runtime. `$0.00` is a valid balance but never a valid transaction amount.

Each mutation requires a caller UUID, typed operation/reason, declared accounts and bounded metadata. The UUID plus the full canonical payload is immutable:

- the first valid submission returns `APPLIED`;
- the same UUID and exact semantic payload returns the original receipt as `ALREADY_APPLIED`;
- the same UUID with any different amount, account, reason, type or metadata returns `CONFLICTING_IDEMPOTENCY_KEY`, writes only an audit attempt, logs a security event and changes no balance.

A single bounded database executor serializes work off the Paper main thread. SQLite uniqueness, foreign keys, `BEGIN IMMEDIATE`, strict checks and triggers remain the final authority. Busy/locked operations return unavailable without partial state when the connection can be proven reusable. Ambiguous commit acknowledgement returns `COMMIT_OUTCOME_UNKNOWN`, fails the service closed, and must be resolved after restart by retrying the exact payload with the same transaction UUID.

### Startup, backup and recovery

An existing database is first opened read-only to prove the ShotzokCore application ID, supported schema, physical integrity and exact schema/history before any read-write/WAL configuration. A valid foreign SQLite file is rejected without being converted or rewritten. A recognized Money database then opens with foreign keys, a busy timeout, `trusted_schema=OFF`, full synchronous/full-fsync behavior and mandatory WAL. ShotzokCore verifies that SQLite actually selected `wal`; rollback-journal/`DELETE` operation is never accepted. A process file lock prevents a second ShotzokCore instance from owning the same database. The plugin JAR contains Xerial SQLite JDBC and its Windows/Linux x86-64 native libraries; the server does not need to provide a driver.

Startup verifies:

- SQLite quick/full integrity and foreign-key integrity;
- application ID, exact schema version/object definitions and exact migration history/checksums;
- required audit identity and all four exact system accounts;
- canonical request bytes and SHA-256 hashes;
- terminal result/request/metadata/ledger counts;
- every ledger posting against its immutable request/account/direction/amount;
- per-transaction and global zero sums, balance-after history, non-negative players and system sign policy;
- every projection balance, revision, last operation and update timestamp against ledger/account history;
- the canonical initial attempt plus exact replays/conflicts for every transaction, and every prior append-only integrity-history summary/counter.
- every Sell request/item hash, aggregate, state revision, transition edge, recovery proof, attempt, Money outcome, completed receipt and outbox payload.

No ambiguous corruption is repaired automatically. Money stays unavailable with a precise startup diagnostic. Preserve the suspect database and logs before attempting recovery.

Every upgrade of an existing database requires an SQLite online backup first, even if a migration was mistakenly labelled non-destructive. The newly created backup is retention-protected, reopened read-only, and must pass physical integrity, application/version, exact schema/history and full ledger reconciliation before migration can begin. Verified backups are kept under `plugins/ShotzokCore/backups/economy/` according to the configured retention count. Schema/history validation runs before each migration commit, and destructive versions must declare their exact target-schema manifest.

For operator backups, stop the server and copy the complete `plugins/ShotzokCore` directory. Do not copy only a live `money.db` while omitting its WAL. Clean shutdown drains accepted operations, rejects new work, checkpoints WAL, closes JDBC and releases the process lock. Forced shutdown closes the commit gate and interrupts SQLite. If the driver was already inside a native commit that cannot be quiesced within both bounded waits, the shutdown/result is explicitly reported as outcome-unknown; preserve the database, restart, and retry only the identical transaction UUID/payload.

### `economy.yml`

`plugins/ShotzokCore/economy.yml` contains infrastructure only: enablement, display name/symbol, the fixed zero start, quoted maximum balance/transaction decimals, database busy timeout, mandatory `database.require-wal: true`, executor queue/shutdown limits, integrity mode and verified-backup policy/retention. `require-wal: false` is invalid and keeps Money unavailable before the database is opened. The file contains no sell prices, auction options or later-phase features.

The file is generated with complete defaults when absent. Existing files are read strictly. Removed owner values are not silently restored; a missing or malformed required value keeps Money unavailable until the owner repairs it.

### ExcellentEconomy/Vault cutover

ShotzokCore Money refuses to run while any other plugin offers a spendable
Money currency (see the authority guard above). A server that previously used
ExcellentEconomy for both Keys and Money must therefore reconfigure
ExcellentEconomy before ShotzokCore Money can start. Do this offline, with the
server stopped:

1. Back up the complete `plugins/ExcellentEconomy/` and `plugins/ShotzokCore/`
   folders, and record their SHA-256 hashes so the backup can be verified.
2. Record the existing ExcellentEconomy balances (Keys and any legacy Money or
   Coins columns) for reference. Nothing imports them.
3. Leave `currencies/keys.yml` as the only active ExcellentEconomy currency
   file. Move `money.yml`, `coins.yml` and any other non-`keys` currency file
   out of `currencies/` (for example into an `archived-non-keys-currencies/`
   folder) rather than deleting them.
4. Configure ExcellentEconomy's Vault integration as:

```yml
Integration:
  Vault:
    Enabled: false
    EconomyCurrency: keys
```

After the restart, ExcellentEconomy should expose only exact `keys`, no
Vault/Vault2 Economy provider and no `/money` or namespaced Money route should
remain, and ShotzokCore Money should reach `READY` at the fixed `$0.00` start.
Legacy ExcellentEconomy `money`/`coins` columns and rows stay in its database
untouched: they are not imported, merged, reset or deleted, and Keys balances
are unchanged.

Rollback is configuration rollback, never balance merging: stop the server,
preserve a separate copy of the post-cutover folders, restore both complete
pre-cutover folders, and restore the compatible plugin JAR. The restored
duplicate Money routes intentionally make ShotzokCore fail closed again. Never
bypass that guard.

### Price catalogue and valuation

`plugins/ShotzokCore/sell.yml` is a separate strict owner-facing file. On its
first creation it receives one explicit quoted positive price for every Paper
`Material` where `isItem()` is true on the running server. The packaged template contains
the seed prices used on the original server; every unlisted material is generated
at the explicit `$0.01` all-items-sellable fallback. Generation is alphabetical
and happens only when `sell.yml` does not exist.

Every item the server knows must have a price, or `sell.yml` fails to load.
Minecraft 26.x added 153 items (listed in `Minecraft26Items`), so a file
written for 1.21.11 cannot list them. `config-version: 3` migrates such a file
before its prices are validated: it adds each of those items that is missing,
at its bundled price, after the last existing price line, and writes a backup
first. The bundled prices copy the closest existing item (poplar like oak,
cinnabar and sulfur stone like tuff, slabs `0.25`, stairs `0.50`). Because
those items did not exist before, the migration never restores a price an
owner removed; a missing older item still stops the load with the usual
message, and the owner's file is left untouched.

The file holds prices for all 153 items whichever 26.x release the server
runs, so updating from 26.1 to 26.3 needs no new prices. Loading skips a
price for a `Minecraft26Items` item that this release does not have yet;
any other unknown name, such as a typo, still stops the load.

After first creation, `prices` is owner-managed. Missing entries are not
restored and later bundled seed changes are not applied. Missing, unknown,
duplicated, malformed, zero, negative, scientific, ambiguous-decimal or
overflowing prices disable Sell with an actionable error. The loader does not
substitute a runtime fallback. One immutable exact-cents snapshot and SHA-256
fingerprint serves GUI settlement, durable prepared sales and packet projection.
A later file change cannot reprice a prepared sale.

Settlement is deterministic base `Material` price times stack quantity. Lore,
names, enchantments, model data, arbitrary PDC and client tooltip content never
increase the price. Exact settlement uses cents; compact display uses
`K/M/B/T`, at most one useful decimal and no `.0`.

### Sell eligibility, Keyshop authenticity and GUI

`/sell` requires the stable `shotzokcore.sell.use` permission and a player. It
opens a real 45-slot custom-holder chest with no confirmation button. Vanilla
Minecraft owns ordinary pickup, placement, right-click splitting, dragging,
Shift-click and double-click collection. This intentionally preserves normal
chest packet sequences used by Mouse Tweaks instead of cancelling and
re-emulating them through a virtual cursor. Ground-item pickup remains vanilla
while the menu is open: moving a stack into Sell really frees a player slot and
the combined durable baseline must not make that pickup fail. An online abort
or open-session crash restores the baseline and returns any genuine surplus,
dropping only the portion that no longer fits instead of destroying it. A real,
uncancelled damage event is allowed and closes the Sell session immediately;
Drop, creative-only and other unrelated external inventory mutation routes
remain blocked.

Every click that would move a journaled item out of the tracked area (the 36
slots plus the Sell chest) or rewrite it in place is also refused while the
chest is open: the offhand swap key over a slot (`SWAP_OFFHAND`, an inventory
click rather than a `PlayerSwapHandItemsEvent`), number-key swaps outside the
hotbar, every bundle insert/extract action, right-clicks with a bundle on
either side, and unknown actions. Left-click moves of a bundle stay allowed, so
empty bundles remain sellable. Independently, a live rollback never rewrites
the whole baseline when part of it cannot be observed: each baseline slot is
refilled only from observed items and everything else observed is handed back
or dropped, so an item that escaped by a route nobody anticipated is logged as
`SECURITY` and never recreated. Only the post-crash path rewrites missing
baseline items, because there they were inside the in-memory chest the crash
discarded; that is sound only while the click filter above closes every
escape route, so a new route is a duplication there.

Before the chest opens, ShotzokCore commits an exact bounded serialization of
the player's 36 visible storage/hotbar slots to SQLite. Opening is acknowledged
only after that journal is durable and the live inventory still matches it.
On Escape, the top inventory is cleared, its sellable contents are canonicalized
into bounded escrow stacks, rejected items are returned, and the exact remaining
player inventory is linked atomically to the immutable `PREPARED` sale. A
playerdata marker is then saved and read back from the primary `.dat` file
before the saga may enter `ESCROWED` or credit Money. Legitimate picked-up
surplus is preserved alongside that baseline and may itself be sold. A crash
while the menu is open restores the durable baseline plus any distinguishable
surplus still present in playerdata; a crash after close resolves by comparing
the saved baseline, post-close inventory and linked sale. When the baseline and
post-close inventory are the same multiset (the sold stacks were picked up
during the session), the inventory cannot tell the two apart: recovery then
continues to escrow only if the verified playerdata marker is `ESCROWED` for
that sale, and otherwise holds the sale instead of cancelling it with the
escrow neither returned nor paid. Ambiguous states fail closed as
`MANUAL_HOLD`.

Join arms the playerdata barrier at `LOWEST` priority, before any other module
can touch the inventory. If Money is terminally unavailable (`FAILED`,
`CLOSING`, `CLOSED`), recovery stops waiting: a player with no Sell evidence
(no recovery marker in playerdata, no escrow placeholder or shulker remainder
in their slots) is released, while a player who has one stays held with the
retained message and a `SEVERE` log line until Money is repaired and the server
restarts. `STARTING` and `ROUTING_CONFLICT` keep waiting. Quit drops the
barrier and the in-memory native sale links for that player (join re-arms and
re-derives both), and a held sale drops its link, so neither pins
`/sell reload` as busy until a restart.

For positively identified Bedrock players, the open Sell chest temporarily
suppresses packet-only Worth and timed-gear countdown overlays. Geyser compares
item components to predict stacking: a stack-total Worth line differs between
quantities and from the unprojected cursor, so it can produce ghost items.
Slots and cursor retain their authoritative components throughout that view;
real item metadata, eligibility, expiry enforcement and settlement are unchanged.
Bedrock clicks (including rejected drops) and native drags receive a coalesced
next-tick inventory refresh after vanilla applies the action. Closing restores
normal tooltips. Detection is done on the server thread through `BedrockClients`;
the packet listener only reads a concurrent view map. Creative inbound security
remains active, including when Sell is unavailable and when both the worth line
and the timed-gear countdown are disabled. This fix for an intermittent
ghost-item symptom reported by Bedrock players has not been verified on a real
Bedrock client.

The native transaction accepts up to 45 canonical escrow stacks, matching all
five rows of the selection chest. Pickups left in the player's own inventory
do not count toward that sale limit. New native escrow items have no player
source slot (`-1` in the immutable payload, `NULL` in SQLite); their ordinal and
display slot identify the escrow stack. Legacy player-slot escrow retains its
unique 0-35 source slots. Money schema v8 migrates the item table transactionally
after a verified backup, preserving existing item bytes, coordinates and hashes.
Native items require a durable session link and cannot enter legacy slot-based
preparation or recovery. An over-bound selection, including shulker expansion, aborts
before destructive mutation: the journaled baseline is restored, genuine
pickup surplus is returned or dropped at the player, and no sale is prepared.
Rollback multiset canonicalization is intentionally not limited to 36 stacks,
because it may need to account for all 36 player slots plus all 45 selection
slots. Failures after the selection chest is cleared retain that exact pre-clear
observation for the same lossless restore path. A real cursor item is part of
the observation and is returned before the cursor is cleared.

If Money rejects after escrow and the complete return does not fit in the 36
player slots, all escrow bytes remain in a durable manual hold; no partial
return or world drop is inferred from an ambiguous recovery state.

Escape with an item on the cursor never destroys it. Paper fires
`InventoryCloseEvent` before it returns the cursor through
`placeItemBackInInventory`; when that does not fit, the return becomes a
`PlayerDropItemEvent`, which the open-session drop barrier cancels, and Paper's
cancelled-drop fallback `addItem()`s into the full inventory and discards the
rest. The Sell close handler therefore takes the cursor into the session before
Paper looks at it. The next-tick submit puts it back into the 36 tracked
storage slots (never the offhand, which vanilla would try); if it does not fit,
the sale is aborted as `CURSOR_RETURN_NO_SPACE` with the leftover counted in
the observed rollback, which returns it or drops it at the player's feet. Any
other rollback of that closing session (quit, teleport, death) also includes
the parked cursor exactly once, and plugin disable hands it back.

A death while the chest is open or in that one-tick closing window is also
covered when the inventory drops. Paper captures the death drops before
`PlayerDeathEvent` and clears the inventory after it, so the ordinary rollback
at `MONITOR` put the chest contents back into an inventory that was about to be
wiped. With `keepInventory` off and the event not cancelled, the player's own
slots are now left exactly as captured and the chest contents plus any cursor
are added to `event.getDrops()` instead (`PLAYER_DIED`); nothing is recreated
from the baseline. With `keepInventory` on, or a cancelled death, the ordinary
rollback into the inventory still applies.

If another plugin cancels the `InventoryOpenEvent` of the Sell chest or of
`/sell history`, the just-created session is rolled back (`NATIVE_OPEN_CANCELLED`)
or discarded and the player gets the unavailable message, instead of staying
in `RESERVING` with no window and every barrier still active.

All interaction paths are authenticated by custom inventory/session identity,
never by title. One player can have only one live/durable native session and one
active sale. Replayed
close callbacks cannot start a second settlement. Only Paper close reason
`PLAYER` submits a non-empty selection. Forced closes such as `OPEN_NEW`,
`PLUGIN`, `DISCONNECT`, `DEATH`, `TELEPORT`, `UNLOADED`, `CANT_USE` and
`UNKNOWN` restore the exact journaled baseline without selling. Quit, kick,
disable and shutdown converge through the same durable recovery state.

An explicit display/item name is ineligible unless the item has current,
versioned ShotzokCore Keyshop provenance. The one vanilla exception is the
exact `WHITE_BANNER` item-name component `block.minecraft.ominous_banner`, so
unmodified ominous banners remain sellable; arbitrary banner renames still
fail closed. Provenance is HMAC-SHA256 over the
normalized product ID and a SHA-256 fingerprint of the full lossless item
template with only the four provenance fields removed. Material, all
components, lore, name, model data, enchantments and unrelated PDC are thereby
bound. Verification also enforces a physical stack-size bound and the current
configured direct-item template; forged, malformed, changed, copied-to-a-
different-template, stale/removed-product and impossible-quantity claims fail.

The one normalization besides the provenance fields and durability is the
server data version. Paper's `ItemStack#serialize()` stamps a top-level
`DataVersion` taken from *the running server* (`CraftMagicNumbers.serializeStack`
-> `NbtUtils.addCurrentDataVersion`), not from the item, so hashing it as-is
would make a Minecraft upgrade alone invalidate every Keyshop item and Sell Axe
in circulation. `KeyShopCanonicalCodec` replaces that one entry with the pinned
1.21.11 value (`4671`, an `Integer` exactly as Paper writes it) before hashing,
so every fingerprint computed on 1.21.11 is byte-identical to before the pin and
a newer server produces the same bytes for the same item. The residual risk is
a future version that changes how a component itself serializes (the
component SNBT strings stay bound); that would still change fingerprints and
needs an explicit migration, never a bump of `CURRENT_VERSION`. A test pins the
1.21.11 golden fingerprint.

An already established key is loaded at startup before, and independently of,
`keyshop.yml` validation. The single `ExpiredGearReaper`, Sell and Auction
are built from it right after Keyshop starts, so a shop file that fails
validation no longer switches timed-gear expiry and block budgets off for the
whole uptime. A key that was never established is still created only once the
shop config validates; if that first config only becomes valid through
`/keyshop reload`, no key is minted mid-uptime (the reaper was built without
one) and direct gear stays unavailable until the next restart.

The 32-byte secret lives under
`plugins/ShotzokCore/data/private/`, receives owner-only ACL/POSIX permissions,
is never logged or placed in public config/item data, and is created with an
atomic durable key plus establishment marker. Partial/lost established state,
symlink/junction traversal or an existing emptied private directory fails
closed rather than silently rotating the key. Existing exact signed template
copies are authenticity-equivalent; normal players must therefore never
receive creative/NBT-copy permissions.

New direct Keyshop gear receives its configured product display name and is
then authenticated before any Keys withdrawal. The issued name is part of the
signed template: any name/component change invalidates the signature. Because
an item that does not verify is never destroyed *or* honoured, such an edit
would also turn timed or block-budgeted gear into permanent gear the reaper can
no longer recognise. `KeyShopTamperGuard` therefore clears the result of every
vanilla `PrepareAnvilEvent`, `PrepareGrindstoneEvent` and `PrepareSmithingEvent`
whose inputs carry any `keyshop_provenance_*` tag (rename, cleared name,
repair, books, disenchanting, netherite upgrade, trims), and of a crafting
repair (`PrepareItemCraftEvent#isRepair`, or a recipe whose result carries the
tags forward). The check is a cheap tag-presence test, not a verification, and
is registered beside the reaper whatever else in Keyshop is up. Plain crafting
that consumes a legacy signed commodity (obsidian, TNT) is unaffected; plugin
anvils that bypass the vanilla prepare events are not covered. Sell and the
Auction House additionally treat *any* item carrying those tags - named or
not - as requiring current verification, so gear whose name was cleared
before this guard existed is refused (`KEYSHOP_TAGS_*` on `/ah`).
Invalid materials, impossible amounts, unknown enchantments and
unavailable provenance fail before charge. One deterministic storage slot must
fit the entire item before withdrawal; a full inventory is refused without
charge, and authenticated gear is never dropped into the world as a delivery
fallback. External command-backed gear cannot prove the resulting stack and is
therefore not issued by the secure direct flow. Preserve legacy items, but
migrate a product to explicit
`material`/`amount`/`enchantments` before future authenticated issuance. Legacy
renamed items without a valid current signature are not destroyed; Sell simply
refuses them. Valid signed Keyshop items may intentionally convert
Keys -> item -> Money.

Non-empty containers other than shulker boxes, bundles, charged projectiles,
container-loot references, stored block inventories and entity-storage items
are retained and refused. A filled submitted shulker is a container transaction, never
a sale of the box: each directly stored eligible stack is priced and escrowed,
while the same shulker is returned with sold slots emptied and ineligible slots
unchanged. An already empty, unnamed shulker is sold at its configured material
price. Custom names are checked both on the shell and on every contained item;
only current authenticated Keyshop names are exempt. The ominous-banner
exception cannot hide a separate anvil display name. Private session/group/slot
markers link each escrowed stack to its returned remainder while the player is
inventory-frozen. A failed Money settlement reassembles every stack in its
original shulker slot; a completed settlement strips the remainder marker.
Crash recovery either observes the exact pre-sale shulker or the exact marked
post-sale remainder and therefore cannot pay twice or duplicate the box.

### Sell Axe chest sales

Keyshop product `gear.sell_axe` costs 1,200 Keys and expires 15 hours after
purchase. It uses the existing signed expiry and countdown; no provenance
version or existing older gear templates changed. Mine a normal or trapped
chest with the current authenticated axe in the main hand. When mining would
complete, the normal block break is cancelled: the chest stays in place and
its eligible contents sell. Right-click opens the chest normally. The player
needs `shotzokcore.sell.use`, Survival/Adventure mode, and permission to break
the chest. Break events already vetoed by protection plugins do not start a
sale. A chest with any viewer is refused, as is an already pending sale.
Double chests include both halves. Ender chests, barrels and placed shulkers
are not Sell Axe targets.

Prices and item eligibility are the same as `/sell`. Already empty shulker
items sell for their material price. Filled shulkers keep their shell and every
unsellable slot; eligible contents sell. A shell emptied during this mining action is
kept even when the sale needs several batches. Renamed shells and renamed
contents are refused unless their current Keyshop signature verifies. Expired
gear is not paid for. Chest sales also produce normal history and Challenge
receipts through the existing atomic Money settlement.

Money schema v9 adds immutable `sell_chest_sources` records containing exact
before/after chest snapshots. Chest escrow has no player inventory source and
is excluded from player-slot recovery. Each batch uses the existing bound of
45 escrow stacks / 4,096 items / 4 MiB; large chests continue automatically.
Both halves remain locked against viewers, hoppers, breaking, explosions and
new adjacent chests until the operation is resolved. Chunk tickets keep the
source loaded. Their ownership is shared through `ChunkTicketRegistry`, so an
RTP in the same chunk cannot release a pending chest sale's ticket (or vice versa).
No player inventory is used as temporary storage.

After durable preparation, the main thread applies the post-sale contents and
a private block-entity proof, requests a save of the chest's own chunk (both
chunks when a double chest straddles a chunk border), and a worker reads the
exact chest coordinates and proof from the region file and forces that file
to disk. Only that verified save permits escrow settlement. The save is
requested once per batch on purpose: each batch is its own sale with its own
`POST` proof, and batch N's post-contents must be durable before batch N is
paid, so one save per mined chest would pay batches without proof.

Bukkit has no single-chunk save, and `World#save(false)` - used here in
earlier builds - serialises every dirty loaded chunk of the whole world on the
main thread, once per batch, which stalled every player for tens of
milliseconds to seconds on a busy world. On Paper's chunk system (Moonrise)
that world save is only a loop calling `NewChunkHolder#save(false)` on every
loaded chunk holder: the dirty chunk is snapshotted on the main thread and
written to its region file by the chunk I/O threads. `ChestChunkSaver` makes
that same call for the chest's chunk(s) only, so the region-file write the
verifier waits for comes from the same server code as before; main-thread cost
is one chunk snapshot. The internals are reached reflectively
(`CraftWorld#getHandle` -> `moonrise$getChunkTaskScheduler` ->
`chunkHolderManager.getChunkHolder(x, z).save(false)`, no `net.minecraft`
names) and resolved once. If that shape is missing, a chunk holder is absent
or the call fails, that batch falls back to the old whole-world save and one
warning is logged: slower, never less safe. Either way the write is
asynchronous and nothing is paid until the verifier sees the proof.

The verifier's fsync (`force(true)`) runs only in the asynchronous verifier
task, never on the main thread, and is kept because it is part of the proof:
with `sync-chunk-writes=false` (as on the original server) region writes are not
synchronous, so a sector the verifier can already read may still be only in
the OS cache.

Money rejection restores the original chest slots and requires a verified return save before
release. Crash recovery accepts each half's exact before or after snapshot,
including a crash between double-chest saves; ambiguous contents stay locked
with their durable source for operator investigation. The immutable sale ID
prevents duplicate Money and receipts. A completed but unreleased journal is
also recovered. Unsupported external/alternative-compression region chunks
fail closed instead of paying without proof; ordinary gzip/zlib/raw region
chunks are supported. A verification failure leaves the chest guarded and is
logged with the sale ID and coordinates; restarting retries its journal.
A `PREPARED` chest sale whose half already shows the post-sale contents is
recovered only if that half also carries this sale's `POST` block-entity proof
(contents and proof are written in the same tick and reach the region file
together); a half emptied by hand to look like the post state holds the sale
instead of paying for items the player kept.

Until the chest journal has been read, every chest is guarded. A journal that
cannot be decoded guards only its own chest (its positions are read from the
header) and is never recovered automatically; overlapping journals likewise
stay guarded and unrecovered. Neither blocks any other chest. When Money is
terminally unavailable the journal cannot be read at all in that process: the
global guard is then dropped (logged as `SEVERE`) and Sell Axe sales are
refused, and the next healthy start re-verifies every pending source against
its snapshots and proof as above. The guard for the hopper, click and move
events returns immediately when nothing is locked and never takes a block-state
snapshot (`getHolder(false)`).

The shipped Keyshop catalogue includes the product; existing `keyshop.yml`
catalogues are never repopulated automatically. To add it to an existing
catalogue, copy the `gear.sell_axe` section from the bundled `keyshop.yml`,
choose an available slot, and run `/keyshop reload` (after a full restart if
the JAR was replaced). No config-version bump is needed.

### Escrow, recovery and completed receipts

No item is removed until its exact lossless Paper serialization, owner,
source/display slots, item/manifest/request hashes, catalogue version, prices,
totals and server-generated IDs are persisted. Escrow uses two playerdata save
barriers:

1. Persist private per-item placeholders plus a `PLACEHOLDERS` recovery marker.
2. Remove those placeholders, persist an `ESCROWED` marker, then advance the
   SQLite saga with the matching recovery proof.

`Player#saveData()` is treated only as a save request because Purpur logs and
swallows write failures. After each request, a bounded off-main verifier reads
the exact primary-world `playerdata/<uuid>.dat` target and accepts only the
typed ShotzokCore sale UUID, phase and 32-byte manifest from the compressed NBT
root. Compressed/decompressed size, NBT depth/node/collection counts and retry
work are bounded. The player remains interaction-frozen until the exact
`PLACEHOLDERS`, `ESCROWED` or `RETURNED` marker is observed; an unreadable,
stale, mixed or ambiguous state is retained and fails closed rather than
crediting or restoring by inference.

Only an `ESCROWED` saga can submit the exact sale UUID as the Phase 1 Money
idempotency key. The Money posting debits `sell_source` and credits the player.
That posting, the immutable receipt, the outbox envelope and `COMPLETED` state
commit in one SQLite transaction. `APPLIED` and exact `ALREADY_APPLIED`
converge to one credit. A conflicting key enters `MANUAL_HOLD`; an ambiguous
commit never generates a second ID.

When Money rejects before posting, the saga retains the item bytes in
`RETURN_PENDING`. Return occurs only when all whole stacks fit. The restored
items and `RETURNED` playerdata marker are saved before SQLite marks the return
complete. A full inventory leaves the claim durable. Ambiguous/corrupt
playerdata, source slots or serialization enter `MANUAL_HOLD`; operators must
preserve `money.db`, the player's data and logs and reconcile the sale ID before
any manual action. Never delete a saga row or independently grant both its
items and Money.

The verified read-back covers plugin failure, orderly shutdown and abrupt
server/JVM/process termination after the playerdata replacement is visible.
Java/Purpur does not provide a portable directory-entry fsync for that rename,
so Phase 2 does not claim cross-file atomicity against host power loss or a
filesystem/storage device that acknowledges and later rolls back metadata.
A live server must use durable storage, backups and host power protection; after
any suspected storage rollback, keep Sell unavailable and reconcile
`money.db`, playerdata and the recorded sale IDs before allowing mutations.

Each trusted `CompletedSellReceipt` contains the sale and receipt UUIDs, player
UUID, exact total, canonical per-Material quantities/subtotals, catalogue
fingerprint, completion time and hash. A synchronous Bukkit event is emitted
only after reading that durable receipt. The read-only service also provides
per-player receipt pages and ordered durable outbox replay by sequence.

`/sell history` renders those receipts as a read-only 54-slot browser. Its
open, generic navigation, next-page, previous-page, refresh and back cues are
independently configurable as `sounds.history-*` in `sell.yml`. The specific
control cues fall back through `history-navigate`; `history-open` falls back to
the ordinary Sell open cue. Config version 2 inserts the two directional page
cues into an older live file with a backup-first, raw-text-preserving migration;
later deletions remain deleted. Inert Previous/Next buttons never play a cue.

Phase 3 binds a separate Challenge database to the immutable Money database
identity and the first activation high-water mark. It consumes only contiguous
terminal `sell_outbox` envelopes after that cutoff. The Money source verifies
the durable outbox identity, payload version, canonical bytes/hash, sale,
receipt, player, event and saga proof before exposing an event. The Challenge
consumer independently validates the receipt hash, Money operation UUID,
manifest/catalogue hashes, canonical material ordering, positive quantities,
checked line sums and exact total. Generic ledger credits, `/pay`-like
transfers, future AH activity, admin adjustments, inventory events, collectors
and player metadata can never enter this path.

Receipt observation, immutable line audit, APPLIED/NO_OP/QUARANTINED decision,
per-definition exact-cent credits, cumulative progress and source cursor
advance commit in one Challenge SQLite transaction. Replays return the
original decision. A sale with no effective matching Challenge is durably
consumed as a no-op and cannot become eligible after an owner changes the
selection. The completion timestamp is assigned to the persisted half-open
Challenge cycle and latest selection effective at that exact instant.
Cycle boundaries are computed as instants: a reset time inside a spring-forward
gap resolves to the shifted instant (02:30 on the gap day happens at 03:30), one
inside an autumn overlap to its earlier occurrence, and every instant belongs to
exactly one contiguous cycle. A synchronous failure while the receipt consumer
computes the current cycle becomes a failed poll and is retried after the retry
delay instead of stalling the consumer.

Malformed or inconsistent receipts are quarantined and advance the cursor only
with that durable decision; source identity/regression/gap ambiguity fails the
Challenge stream closed. Challenge failure never rolls back, duplicates or
changes the already completed sale/Money. Outbox rows and receipts are retained
indefinitely; no pruning job exists. Operators must therefore monitor database
growth. Any future pruning would need a defined retention and load target.

### `/sell` feedback delivery

Every applicable `sell.yml` message has independent `text` and `delivery`
fields. Supported delivery values are `ACTION_BAR`, `CHAT` and `DISABLED`.
Bundled defaults use `ACTION_BAR` for player-only/no-permission, unavailable,
invalid, empty, preparing, success and retained feedback. A legacy scalar
message remains valid and defaults to `ACTION_BAR`. Missing, malformed or
unknown delivery values emit a warning and deterministically fall back to
`ACTION_BAR`; an action-bar route for a console sender falls back to readable
normal sender output. Operational/security diagnostics remain in the server
log even when player copy is disabled. Identical replayed callback feedback is
suppressed within one short transition window.

### Phase 4 player Money commands and payments

`plugins/ShotzokCore/money-commands.yml` is the strict owner-facing Phase 4
configuration. Existing files are not silently patched when an owner removes a
field: a missing required value fails the player Money command module closed
without weakening the Phase 1 ledger. It controls module enablement,
`allow-offline-payments` (default `false`), the per-sender cooldown, exact
positive minimum/maximum payments bounded by `economy.yml`, four permissions,
every message/delivery mode, and success/failure/toggle sounds.

Supported commands and permissions are:

```text
/balance                         shotzokcore.money.balance
/bal                             shotzokcore.money.balance
/money                           shotzokcore.money.balance
/balance <known-player>          shotzokcore.money.balance.others
/money <known-player>            shotzokcore.money.balance.others
/pay <known-player> <amount>     shotzokcore.money.pay
/paytoggle                       shotzokcore.money.paytoggle
```

Own-balance and payment commands are player-only. Console may query a target
only with the other-balance permission. Target lookup never calls
`Bukkit#getOfflinePlayer(String)`: it performs a case-insensitive exact match
against online players and legitimate persisted server player history.
Partial, malformed, ambiguous and never-seen names fail closed. UUID remains
authoritative across case changes and renames; self-payment is rejected after
UUID resolution. Offline recipients are accepted only when the owner enables
that policy and the account is already known.

Payment input ultimately resolves through exact `MoneyAmount` cents. Unsigned
plain decimals such as `1`, `1.5`, and `1.50` are accepted. `/pay` also accepts the shared exact,
case-insensitive `k`, `m`, `b`, and `t` suffixes, including `1k`, `1.5m`,
`2B`, and `1t`. The shipped maximum payment and Money transaction limit are
both `$1T`; the recipient's resulting balance must remain within the same
`$1T` maximum-balance invariant.
Zero, signs, whitespace, commas, scientific notation, NaN/infinity, more than
two decimal places, malformed text, overflow, and configured-limit violations
are rejected without rounding. Authoritative display is exact, for example
`$1.50`.

Every accepted `/pay` creates one server-generated UUID and submits one
transaction to the serialized Money ledger. With Bank's default 3% payment
tax, `TAXED_PLAYER_TRANSFER` atomically debits the gross amount, credits the
recipient the net amount, and burns the fee in `payment_tax_sink`. Fees round
down to whole cents. A zero fee uses `PLAYER_TRANSFER`. The sender cannot
spend legacy reserved bank tax (see Bank, collection-time tax) or become negative. Ledger idempotency makes a retry of that same immutable
operation apply at most once. A commit-outcome-unknown response is explicitly
non-definitive and never creates a replacement UUID; reconcile the original
audit record. Players never see raw storage errors, UUIDs, or ledger details.

`/paytoggle` defaults to accepting and persists `receive-payments` in
`data/settings/data.yml`. A change becomes effective only after its atomic
settings write is acknowledged. `/pay` snapshots recipient identity,
acceptance and the online/offline policy at its authoritative main-thread
submission point; a later disconnect or toggle does not undo an accepted
transfer. There is no operator bypass. Phase 8 exposes that same authoritative
preference in `/settings`; the GUI and `/paytoggle` do not maintain duplicate
state. A recipient the sender cannot see (vanished staff) counts as offline for
that sender, so online-only `/pay` answers `recipient offline` exactly as it would
for a real offline player and never reveals a vanished account. The per-sender
cooldown entry is dropped once it has expired (on the next payment, lookup or
quit); an unexpired entry survives a relog so reconnecting cannot skip it.

Successful payment feedback has a separate `payment-chat-messages` player
setting which defaults on. On routes the configured sent/received text to chat;
off keeps the feedback in the action bar. A configured `DISABLED` message or
blank text remains disabled and is never re-enabled by the personal setting.

Each `money-commands.yml` message supports `ACTION_BAR`, `CHAT`, or `DISABLED`;
invalid values warn and use the per-message documented fallback. Action-bar
delivery falls back to normal output for console. Applicable placeholders are
`%amount%`, `%balance%`, `%player%`, `%sender%`, `%recipient%`, `%minimum%`,
`%maximum%`, and `%cooldown%`. Audit metadata is bounded to the command and
offline-policy context and contains no secrets or network identifiers.

Successful `payment-sent` and `payment-received` entries configured as
`ACTION_BAR` are also mirrored into normal player chat. The same configured
text is rendered once for both channels, so senders and recipients get an
immediate action-bar confirmation plus a durable chat record. `CHAT` remains
chat-only and `DISABLED` still suppresses the confirmation completely.

`PLAYER_TRANSFER` never creates `sell_receipts` or `sell_outbox` rows.
Therefore `/pay` cannot progress sell-earnings Challenges.

### Phase 5 Auction House

`plugins/ShotzokCore/auction-house.yml` owns the complete Phase 5 product.
The current config version is `14` (`AuctionConfigLoader.LATEST_CONFIG_VERSION`).
It enables the shipped public product, adaptive search input,
listing presentation, optional Browse/Yours filler, expanded search grammar,
read-only shulker previews, permission-based active-listing limits and individually
configurable sound cues, plus the cyclic Yours filter and Browse-return navigation.
A file already at `14` is never rewritten, and neither is a file at `15`: an
earlier JAR shipped `15` only as a marker for the optional directional page
sounds, so the loader accepts it as-is. Anything above `15` is rejected.

Migrating a file older than `14` takes a timestamped config backup and adds
only missing leaves; existing slots, copy, materials, lore and owner values are
preserved. Every such migration adds `browse.listing-display`,
`browse.items.filler.enabled` and `yours.items.filler.enabled` if they are
missing. These are required keys, so the migration fills them back in for any
pre-`14` file, including one where the owner removed them after version `5`.
This keeps an older file loadable. Other keys are added only by the version
step that introduced them. Once a file is at `14`, a removed required key is
not restored and AH fails closed. The
stable permissions are `shotzokcore.auction.use`,
`shotzokcore.auction.sell`, and `shotzokcore.auction.buy`. The shipped rank
tier uses `shotzokcore.auction.limit.rank` and is denied by default.

New listings expire after **24 hours without a rank** and **7 days with a rank**. `listing-duration-seconds` remains the ordinary duration (86400 by default). The optional `rank-benefits.permission` is `shotzokcore.auction.limit.rank`, and `rank-benefits.listing-duration-seconds` defaults to 604800. A rank never gets a shorter duration than the ordinary one. Eligibility is checked when the listing is created; the confirmation displays that duration. Existing listings retain their stored expiry even after rank changes or reloads. Older owner files use these code defaults without a schema bump or rewrite. LuckPerms must grant the configured node to the intended paid/creator ranks.

The command lists the entire authoritative main-hand stack. `/ah sell` accepts
unsigned plain decimals with at most two decimals plus the case-insensitive
exact suffixes `k`, `m`, and `b`; for example `1k`, `10k`, `100k`, `1m`,
`10m`, `100m`, `1b`, and `1.5k`. It rejects zero, signs, whitespace, commas,
scientific notation, rounding and overflow. The shared ledger/config
`MoneyAmount.parse` remains strict and does not accept suffixes. Defaults are a
`$0.01` minimum, `$1,000,000,000.00` maximum, six
PREPARING/ACTIVE listings per seller and a 24-hour ordinary listing duration.
Players with `shotzokcore.auction.limit.rank` receive 15 slots. Additional
`limits.permission-overrides` may be configured; the highest matching limit
wins. The resolved server-side value is still enforced inside the same atomic
SQLite listing preparation, so permissions cannot bypass the authoritative
count.
The maximum price may not exceed either Money transaction or balance limits.
The 1 MiB item-serialization default is configurable up to the schema's 4 MiB
hard bound.

All ordinary valid item components are preserved losslessly, including
enchantments, arbitrary safe PDC and non-empty container contents; container
contents do not receive recursive valuation. AIR and every explicit
custom/modern item name are rejected. The only renamed exception is an item
whose current complete Keyshop template and signed fingerprint pass the
existing private HMAC provenance verifier. Lore, material, model data and
single boolean markers are never authenticity.

On Paper 1.21.11, eligibility distinguishes an explicit component patch with
`isDataOverridden` from the effective default `ITEM_NAME` inherited by every
ordinary material. The inherited translation name is not a rename; an
explicit `ITEM_NAME` or `CUSTOM_NAME` override is.

Listing confirmation uses a custom holder/session identity, not its title.
The screen displays a clone of the stack but is never a real container. Every
click or drag on a view whose top inventory is an `AuctionConfirmationHolder`
is cancelled, even when its session has already ended. Closing the screen
clears it, so the preview never reaches the player. Confirm closes the screen
before any refusal (inventory barrier held, another module's transfer running,
an unreconciled auction marker), so a refused confirm cannot leave the screen
open. The title, preview/Confirm/Cancel slots, both control materials, MiniMessage
names/lore, `%price%` and `%duration%` copy, messages, delivery modes and
open/navigation/search/confirm/cancel/success/failure sounds are owner-configurable.
Every cue has independent `enabled`, `sound`, `volume` and `pitch` values. The personal
Auction Sounds preference is a master switch above those config values. Opening Browse is
silent by default.
`ACTION_BAR`, `CHAT` and `DISABLED` follow the
same safe sender behavior as Sell/payment copy. Missing required infrastructure
fails AH closed; existing files are not silently repopulated after an owner
removes a required field.

The item lifecycle is:

```text
PREPARING -> ACTIVE -> SOLD
                    -> CANCELLED
                    -> EXPIRED
PREPARING -> CANCELLED
PREPARING/ACTIVE -> QUARANTINED (fail-closed operator evidence)
```

A durable PREPARING row and exact serialized item/hash exist before Bukkit
removes the stack. Paper inventory/playerdata work stays on the main thread;
SQLite work runs only through the bounded serialized Money executor. During
the asynchronous prepare barrier, clicks, drags, inventory opens, held-slot
changes, drops, swaps, pickups, interaction, damage and teleports are blocked.
Activation follows only a verified primary playerdata `AUCTION_ESCROWED`
marker. Aborting preparation follows only a verified `AUCTION_RETAINED`
playerdata state. A disconnect or ambiguous save leaves PREPARING evidence for
login recovery rather than guessing. Login recovery walks every PREPARING
listing of the seller: one ambiguous row (its exact item is not in the
inventory) is logged and stays held in PREPARING for an operator, but the
remaining rows and the seller's pending claims are still recovered.

The playerdata marker (`auction_recovery_id/phase/manifest`) has exactly one
slot, shared by `AUCTION_ESCROWED`, `AUCTION_RETAINED`, `AUCTION_DELIVERED`
and `AUCTION_RECLAIMED`. These rules keep it from being lost:

- No listing, retention proof or claim writes a new marker while any auction
  marker is present. `/ah sell` confirmation, claims and purchases reconcile
  the existing marker first.
- `reconcileMarker` is the only code that decides what a marker means.
  Delivery phases go to receipt recovery. Escrow phases are checked against the
  exact listing the marker names. A PREPARING listing is verified and then
  activated (`ESCROWED`) or aborted (`RETAINED`). An `ESCROWED` marker whose
  listing has already left PREPARING is settled. A `RETAINED` marker is settled
  only when its listing is CANCELLED.
- A marker is cleared only after an `APPLIED`/`ALREADY_APPLIED` result, and
  only while it still names that exact identity and manifest. The Money
  service reports `STORAGE_UNAVAILABLE`, `ROUTING_CONFLICT` and
  `COMMIT_OUTCOME_UNKNOWN` as results, not exceptions. None of these ever
  clears a marker.
- If activation after a verified escrow does not apply, the player stays held,
  like an uncertain delivery. A GUI completion cannot release them. The marker
  is reconciled immediately, and again on reconnect or restart if SQLite is
  unreachable. If the commit did land, the listing is found ACTIVE and the
  marker is settled without a second activation.

The narrow internal purchase API accepts only listing UUID, expected immutable
revision, buyer UUID and one server-generated operation UUID. It rereads the
authoritative row, rejects self/stale/non-ACTIVE purchases, and posts an exact
two-player `AUCTION_SETTLEMENT`. Buyer debit, seller credit, `SOLD` transition,
buyer delivery intent and seller notification commit together. Tax and listing
fee are fixed at exactly `$0`; neither `AUCTION_TAX` nor
`auction_tax_sink` participates. `/paytoggle` is irrelevant to the voluntary
seller credit, and the seller may be offline. Seller balance overflow or buyer
insufficiency leaves the listing ACTIVE and changes no balance.

Concurrent buy/cancel/expire operations are serialized and guarded again by
conditional state/revision updates, so exactly one terminal edge wins. A
purchase operation replay uses the same immutable UUID/payload and can apply
at most once. `COMMIT_OUTCOME_UNKNOWN` must be reconciled by retrying only that
operation UUID; a restart returns the original applied result without another
debit. `AUCTION_SETTLEMENT` creates no Sell receipt/outbox and therefore never
progresses Challenges.

Sold and returned items become durable delivery claims. Claim delivery first
leases one delivery UUID in SQLite, writes the exact item plus an
`AUCTION_DELIVERED`/`AUCTION_RECLAIMED` playerdata marker, verifies the primary
playerdata file, and only then marks it delivered. A restart with a proven
marker acknowledges the existing lease without handing out another item. Full
inventory, disconnect, unreadable bytes or uncertain persistence retains the
claim; nothing is dropped or automatically refunded. Sold proceeds need no
manual claim. Seller notification rows are retained for the Phase 5B
Yours/history surface.

The lease is always requested from SQLite, never inferred from a snapshot.
A Claimable row or a cancel replay can be stale, so a snapshot in any state
other than PENDING or LEASED is refused before the inventory is touched. A
LEASED snapshot presents its own lease token. `leaseDelivery` answers
`ALREADY_APPLIED` only while the row is still LEASED to that exact token, and
`ILLEGAL_STATE` once it is DELIVERED. The durable row it returns must be
LEASED to the presented token before anything is inserted. As a result,
clicking an old Claimable entry, or replaying a cancel that returns an
already-delivered claim, can never hand the item out twice.

An uncertain delivery retains its inventory barrier and sole receipt; another
claim, listing or GUI completion cannot release it. The shared inventory guard
also blocks commands, entity interactions and death drops during this window.
On reconnect/restart, receipt recovery looks up that exact delivery UUID and
owner before processing another claim, including receipts whose delivery is
already complete and no longer appears in the pending page. A verified LEASED
receipt completes without inserting items again. Failed verification or ledger
finalization stays held. Callbacks belonging to a departed player connection
cannot modify its replacement. Money Shop and event entry also respect this
inventory ownership boundary.

A connection is identified by its `Player` instance, not only its UUID. A
cancel or purchase that commits after the player left (or after they relogged)
never starts a delivery for the stale `Player`: the durable claim simply stays
PENDING and the next login's recovery hands it over. No delivery acquires a
barrier for a connection that is no longer current, a late lease/verify/complete
callback releases the barrier it acquired only while no replacement connection
is online, and the GUI's barrier release for a stale `Player` leaves a
replacement connection's barrier untouched. Without this, `onQuit` released the
guard, the late callback re-acquired it, and the next login stayed frozen
because no marker existed for recovery to reconcile.

Timed Keyshop gear that expired in escrow closes its claim without inserting
anything or writing a marker. If that `completeDelivery` does not apply
(`STORAGE_UNAVAILABLE`, `ROUTING_CONFLICT`, `COMMIT_OUTCOME_UNKNOWN`), the player
is released rather than held: no item moved, and a held player would have
nothing for login recovery to reconcile. The row stays LEASED to its token, and
the next claim click or login recovery re-presents that token and replays the
completion idempotently.

Purchase confirmation closes while the authoritative settlement and delivery
proof run, keeping the inventory barrier fail-closed. After an applied purchase
has finished its delivery callback, Browse reopens with the exact prior search,
sort, page and origin; terminal non-ambiguous purchase failures return to the
same Browse context as well. An outcome-unknown result remains closed while its
reconciliation/recovery path runs. If another transfer or an unreconciled marker
refuses the purchase barrier, the confirm (or Browse quick-buy) click reports
`storage-unavailable` and stays usable; it is not left marked as processing.

A cash-funded checkout settles the purchase inside the Bank's cash transaction,
so the purchase call that follows is a replay that answers `ALREADY_APPLIED`
without the delivery row. The buyer's delivery for that listing is then looked
up and handed over through the same silent purchase delivery, so only the
purchase message and cue play. If it cannot be found it stays Claimable.

Cancelling an active listing and claiming a returned item refresh the current
Yours filter in place. The GUI is not closed or redirected to Claimable as part of
the asynchronous durable transition; repeated item clicks are blocked until the
operation has reached a terminal result.

Expiration uses persisted absolute timestamps, bounded batches (default 50),
a 1,200-tick polling interval and a configurable failure backoff (default
6,000 ticks). The cutoff selects due rows only; every resulting transition and
claim records the actual processing time. Cutoffs outside Java's
epoch-millisecond range saturate for selection without creating future-dated
claims, while listing timestamps outside SQLite's signed-64-bit millisecond
range are rejected before persistence. Active, claimable, leased and audit
rows are not pruned. Startup
recomputes item SHA-256 values and checks transition heads/counts, delivery
cardinality, delivery proofs and every SOLD-to-posted-Money link. Ambiguous AH
state blocks AH mutations only; the shared Money service remains usable unless
the underlying Money ledger itself is corrupt. Operators must preserve
`money.db`, WAL/SHM and verified backups and repair/quarantine from audit
evidence rather than editing rows.

The public `/ah` GUI has 54 slots. Slots `0-44` contain at most 45 listings.
The shipped bottom row is Search `46`, Filter `47`, Previous `48`, Refresh
`49`, Next `50`, Yours `51`, and ordinary `/sell` at `52`; `45` and `53` are
fillers. Every control slot is independently configurable but must remain
unique inside `45-53`; a collision or out-of-row value fails Auction closed.
`browse.items.filler.enabled` is the global AH filler master;
`yours.items.filler.enabled` can additionally disable filler only for Yours.
When the global switch is false, unused Browse and every Yours filter-view
cell are true AIR. Previous/Next are always rendered, including on a one-page
result, but an unavailable direction is inert. Browse and Yours titles accept
`%page%` and `%pages%`; the shipped Browse title is `Auction House [1/1]`.
Search and Filter deliberately remain in that order. Auction listing creation
remains `/ah sell <price>`.

`sounds.page-next` and `sounds.page-previous` are optional. Migrating any file
older than `14` inserts them once, without overwriting existing sound values.
In a version `14` or `15` file a missing cue is not restored. It falls back to
the `navigate` cue, so deleting either one is still the owner's choice.

Left-clicking a public listing is the only path to purchase confirmation.
Right-clicking a shulker listing opens a custom-holder 36-slot read-only view:
slots `0-26` are clones of its exact contents and the final row contains a
configurable filler and Back button. Every click and drag is cancelled; the
preview neither mutates escrow bytes nor grants/moves items. Its title, Back
slot, filler toggle, materials, names and lore are configured under
`shulker-preview`. Escape follows the normal AH origin navigation rules.

```text
| empty | Search | Filter | Previous | Refresh | Next | Yours | Sell | empty |
```

`/auction` is a Minecraft alias of `/ah`, with the same arguments and permissions.
`/ah <playername>` filters active listings to that exact known seller UUID.
Name matching is case-insensitive, uses local server history (including offline
and Bedrock players), and makes no external profile requests. An exact known
name takes precedence over item search; ambiguous names are rejected. Reserved
subcommands still take precedence. Other text retains the existing item-search
grammar. The seller filter is retained through refresh, paging and purchase
navigation; menu search and Discord's read-only auction search share this lookup.

`/ah <query...>` applies search directly and is always available. The Search
button chooses native input in this strict order:

1. A positively Floodgate/Geyser-identified Bedrock player receives a native
   Cumulus CustomForm when that optional API is usable.
2. A compatible Java player receives Paper's native Dialog text input.
3. Older Java clients (and Bedrock without a usable Forms API) receive a
   packet-only fake sign editor when PacketEvents is available.
4. The existing custom-holder Anvil is the final fallback.

This uses the same `com.shotzok.settings.ClientSupport` capability decision as
`/menu` and `/settings`; Bedrock detection intentionally precedes ViaVersion's
downstream Java protocol. The existing
`settings.yml client-support.dialogs.minimum-protocol` remains the configured
Java Dialog boundary (default `771`, Minecraft 1.21.6). Without ViaVersion, a
normal Java connection to Paper 1.21.11 is treated as modern, while any Dialog
capability/linkage failure falls back safely. Floodgate, Geyser and ViaVersion
remain optional and are accessed without shading or mandatory class loading.

Each external input is bound to player UUID, an unpredictable single-use
nonce, prior query/filter/page context and a configurable timeout. Wrong,
duplicate, stale and late callbacks are ignored. Cancel restores the exact
prior browse context. Dialog Escape is disabled so it cannot bypass the
explicit Cancel path. Bedrock callbacks and PacketEvents sign packets are
handed back to the Paper main thread before GUI work.

The sign editor spoofs a client-only sign, cancels only the exact matching
`UPDATE_SIGN` packet before world processing and restores the real client
block on submit, move, teleport, disconnect, timeout, replacement or plugin
shutdown. It never places a server block. Raw input is passed directly to the
existing parser and never interpolated into a command.

`search-input` configures `modern-java`, `bedrock`, `legacy-java`, the mandatory
`ANVIL` fallback, timeout, Dialog/Form text and safe Dialog width. Invalid
provider enum values warn and select a deterministic safe default; invalid
structural bounds fail Auction configuration closed without affecting direct
Money/Sell/Challenge services.

The deterministic grammar is case-insensitive, bounded to 64 characters/eight
tokens by default, and applies AND semantics. Spaces and commas separate
constraints. Shipped examples are `/ah stone 64`, `/ah stone stack`, and
`/ah effi 5, unbreak 3, mend pickaxe`. A standalone number requires that exact
listing quantity; the configurable `stack` and `fullstack` aliases mean exactly
64 items. Enchantment levels are
optional: omitting one matches that enchantment at any positive level, while
an explicit Arabic level requires that exact level and is bounded to `1-255`.
This means `/ah mending` and `/ah blastprot` work without appending `1`, while
`/ah blastprot 4` remains an exact-level search. Aliases are inert text-to-constraint
mappings, never regex or scripts. Filter cycles exactly through Lowest Price,
Highest Price, and Recently Listed; query/filter survive paging and refresh.

The bundled alias catalog covers every current vanilla enchantment family,
including mace enchantments, common abbreviations such as `sharp`, `unb`,
`mend`, `silk`, `qc`, and `wb`, equipment/container categories, and common SMP
terms such as `gapple`, `egap`, `obby`, `echest`, `totem`, `crystal`, `rocket`,
and `xpbottle`. When upgrading a version 5 file, config-version 6 adds only the
newly shipped aliases once: custom owner targets win, and deliberately removed
legacy Phase 5 aliases are not restored. Config-version 7 adds only `stack`,
`fullstack`, and `unbreak` to existing version 6 files, again without replacing
owner targets or restoring unrelated removed aliases. Aliases remain fully
configurable under `search.aliases`, including `quantity:<amount>` targets.
Config-version 8 adds the new `shulker-preview` section to existing version 7
files after a config backup. It also raises only the exact unchanged legacy
`$1m` maximum-price default to `$1b`; every custom owner maximum remains
untouched.

Search also indexes at most the 27 direct contents of a shulker listing, one
level deep. `/ah prot 4 shulkers` therefore finds a shulker containing either
Protection IV armor or a Protection IV enchanted book. Multiple item/enchant
constraints must all match the same contained item; properties from separate
items are never combined into a false match. Nested containers are not
recursively indexed.

Active searchable metadata is an immutable thread-safe RAM snapshot capped at
10,000 rows by default. Each row additionally contains at most 27 immutable
direct-content summaries. It contains IDs, revisions, quantity, material tokens,
enchantments, categories, and sort keys—not serialized item blobs. Search/sort
runs on a one-thread bounded executor; rendering batch-reads at most 45 exact
rows from SQLite. Generation/session tokens discard stale results. SQLite is
always purchase authority and rereads listing state, revision, seller, price,
and escrow bytes before confirmation and again before settlement.

The index is rebuilt from SQLite page by page at startup and after a
`COMMIT_OUTCOME_UNKNOWN` purchase, and then becomes ready. Only a completed
rebuild marks it ready. A single listing activated into an empty or
half-built index does not. Activations and removals that arrive while a
rebuild is still reading are recorded and re-applied after the rebuilt
snapshot is installed. A listing listed during the rebuild is therefore not
dropped, and one sold or cancelled during it is not resurrected.

Each rebuild owns a token. A page chain whose token was superseded (by
`failIndex`, for example when a live activation overflows the index mid-rebuild,
or by a newer rebuild) stops at its next page and never installs its snapshot.
A recovery rebuild (startup, failure, `COMMIT_OUTCOME_UNKNOWN`) logs its READY
line at INFO again; routine Refresh resyncs log it at FINE.

Browse Refresh re-renders from the RAM index and re-reads the displayed rows
from SQLite. It does not wait for, or force, a full scan. At most one
Refresh-triggered background resync runs per 30 seconds server-wide
(`AuctionPublicGuiController.REFRESH_REBUILD_INTERVAL_MILLIS`), and browsing
keeps using the current index while it runs. If that resync cannot read SQLite,
the already-ready index (which every live mutation kept current) keeps serving
Browse and Discord's read-only page; only capacity or invalid-escrow failures,
or a failed recovery rebuild, take the index offline.

The Auction sort preference and the Bounty sort preference share
`data/ui-preferences.yml` through one `PlayerUiPreferenceStore` owned by
`ShotzokCorePlugin.uiPreferences()`. The store is loaded once and never
re-created per module, because each flush rewrites the whole file.

Browse items are GUI-only clones that preserve the normal item tooltip and
then append up to four configured Auction lines in this fixed order:

```text
Price: $3K
Seller: Steve
Time Left: 23h 55m 7s
Worth: $9
```

The shipped templates use neutral/white labels and green values. `Price` is
the authoritative listing price in compact display form. `Seller` comes from
the bounded local server-history/join cache for the authoritative seller UUID;
GUI rendering never performs a profile or network lookup. `Time Left` uses
the persisted expiry timestamp and one captured render clock, clamps at `0s`,
and includes days when required. Public ACTIVE rows that have already expired
are removed from the RAM view and must pass the normal authoritative state
transition before any interaction can succeed.

`Worth` uses the exact current immutable in-memory `/sell` catalogue snapshot
and calculates material unit cents multiplied by the exact stack amount with
checked integer arithmetic. It is presentation-only: it never changes the
listing price, settlement, tax/fee, Challenge progress, escrow bytes, or item
identity. When the Sell catalogue is unavailable,
`browse.listing-display.worth-unavailable.policy` selects configured `N_A` text
or omission of only the Worth line; zero is never invented and YAML is never
read during rendering.

`browse.listing-display` owns all four configurable templates, unknown-seller
copy, unavailable-worth behavior, countdown interval/separator and
day/hour/minute/second suffixes. One shared bounded main-thread timer updates
only currently displayed Auction clones and only when the rendered values
change; it performs no SQLite or YAML query per tick. A display-control marker
suppresses the standalone global Sell projection, so AH displays exactly one
explicit `Worth:` line. Setting any of the four line templates to `''` disables
that line completely; non-empty templates must retain their matching dynamic
placeholder. No line has a leading `~`, and authoritative
ItemStack lore, components and PDC remain unchanged.

Purchase click performs an exact main-thread capacity plan, including partial
compatible stacks, before opening confirmation. Confirm is single-use,
rechecks capacity and authority, and submits one operation UUID. SQLite
atomically performs exact buyer debit, offline-capable seller credit, SOLD
transition, delivery intent, and notification with zero tax/fee.
`COMMIT_OUTCOME_UNKNOWN` retries only the same immutable operation once.

`Yours` provides one cyclic Filter control for Active, History, and Claimable
with no `All` state and 45 content slots. Changing the filter resets to page 1
and refreshes the same open inventory; a generation token discards late results
from a previously selected filter. The shipped control row is Previous `45`,
Filter `47`, Refresh `49`, and Next `53` (`yours.slots`). There is no separate
Back button: Previous on page 1 acts as Back.
Clicking an Active listing performs seller-only cancellation immediately,
without a confirmation screen. SQLite first creates the durable seller-return
claim. If the complete stack then fits (including compatible partial stacks),
the normal leased claim flow delivers it to the inventory; otherwise the whole
item remains Claimable with no partial delivery. History is read-only because
proceeds were automatic, and Claimable distinguishes purchased delivery from seller return.
Individual claims are capacity checked and durably delivered. Previous on
Yours page 1 returns to Browse with the prior query/sort/page; on later pages it
moves back normally. The bounded UI query currently exposes up to 100 rows per
filter while SQLite retains all audit/history evidence.

A few small strings are optional keys that are not shipped in
`auction-house.yml`; an absent key uses a code-level default equal to the text
that was hardcoded before, and an invalid one warns and uses that default:
`browse.selected-marker` (`<green>●`) and `browse.unselected-marker`
(`<dark_gray>○`) render the Browse and Yours filter marks;
`yours.claim-labels.purchased` (`<gray>Purchased delivery`) and
`yours.claim-labels.seller-return` (`<gray>Seller return`) label Claimable rows.
The listing confirmation's `%duration%` uses the configured
`browse.listing-display.countdown.hour-suffix`/`second-suffix`, and the anvil
search fallback shows the configured `search.input-item.name` when no query is
active.

Seller notifications are durably acknowledged before display, producing
at-most-once live copy; Sold history remains the recovery surface if the
process stops between acknowledgement and display. `/paytoggle` does not
apply, AH never creates Sell receipts/Challenge progress, and ExcellentEconomy
Keys remain untouched.

`/settings` exposes a dedicated Auction House category with exactly three
default-on player preferences: Purchase Confirmation, Auction Sounds and Sold
Notifications. Disabling Purchase Confirmation skips only the preview GUI;
the authoritative listing/capacity recheck, operation UUID, Money transaction
and durable delivery flow remain identical. Disabling Sold Notifications still
durably acknowledges the notification so it cannot replay or build a backlog;
Sold history remains available. Auction Sounds affects audio only. Critical
errors and safety messages are never suppressed. Shulker Preview deliberately
has no player setting.

Native `/settings` dialog button width is configurable in `settings.yml` as
`dialog.button-width` (pixels). Minecraft controls native button height and
the fallback chest GUI uses Minecraft's fixed slot size.

Phase 5B was accepted on a local Java 25 / Purpur 1.21.11 server with two
players. The run covered the exact browse row, all three shipped search
examples, all sort modes, refresh, an exact zero-fee purchase, duplicate/stale
click safety, Sold history, cancellation and reclaim, the ordinary `/sell`
route, and rejection of a completely full 36-slot inventory before
confirmation. A full restart rebuilt the RAM index from SQLite, kept the active
listing and Sold history, and replayed neither Money, delivery nor Challenge
progress. ExcellentEconomy Keys data was unaffected. The JAR bundles the SQLite
JDBC runtime and natives and does not shade Paper, Bukkit or PacketEvents APIs.

### Item Prices (`/worth`, `/prices`)

`/worth` opens a read-only 54-slot catalogue built from the current immutable
Sell snapshot in RAM. Slots 0-44 contain one unit of every positively priced
item. The bottom row provides configurable Search, Filter, Previous, Refresh,
Next and Sort controls; filler, slots, materials, names, lore and all messages
live in `worth.yml`. Sorting supports alphabetical name, highest price and
lowest price. Filters are multi-category and cover All, Blocks, Tools, Food,
Combat, Potions, Books, Ingredients and Utilities.

`/worth <item name>` resolves an exact material or configured alias first, then
a unique partial match. One match returns the configured action-bar unit price;
multiple matches open the catalogue with that query applied. `/prices` is an
alias. The GUI Search control uses the same capability-aware dialog, Bedrock
form/sign and anvil fallback as `/ah`. Search state survives pagination,
sorting, filtering, refresh and cancelled input. Both AH and Worth show the
current query on their Search item; left click edits it and right click clears
it without interpreting dynamic query text as MiniMessage.

Prices use `sell.yml`'s `currency-symbol`, the same source `/sell` formats
with; Worth has no symbol of its own. Three optional presentation leaves are
not shipped in `worth.yml` and keep today's text when absent, so no live file
needs editing: `gui.search-placeholder` (the anvil search input name, default
`Type a search`), and `gui.marks.selected` / `gui.marks.unselected` (the
Filter and Sort markers, default `<green>●` and `<dark_gray>○`). A present
leaf must be text; no config-version bump is involved.

`worth.yml` provides independent open, navigation,
next-page, previous-page, filter, sort, refresh, back, search, successful-lookup and
failure sound cues. Every cue has its own `enabled`, `sound`, `volume` and
`pitch`; opening the catalogue is silent by default. The five split control
cues fall back to `navigate` when absent, preserving older live configs without
a migration or version bump. Inert page arrows never play a cue.
The loader also accepts the accidentally published version `3` marker without
rewriting it; that release added only optional directional sound leaves.

The derived catalogue is fingerprint-cached and rebuilt only when the Sell
snapshot changes. GUI rendering reads no SQLite state and performs no YAML
lookup. Display clones carry the existing UI-control marker so the packet-only
global worth projection cannot add a duplicate price line. Nothing in this
module can settle a sale, mutate Money, change Challenges, or modify a player
item.

### Packet-only global worth

The extra item lore is controlled by `sell.yml`:

```yaml
worth-projection:
  enabled: true
  format: "&7Worth: &#80FF00%worth%"
```

`%worth%` includes the currency symbol and compact total stack value. The format
supports ampersand/hex colours or MiniMessage (one syntax per string), must keep
`%worth%`, and is limited to 128 characters. Set `enabled: false` to hide this
line; `/sell reload` applies changes. Existing owner files are not overwritten:
when the section is missing, the loader keeps the legacy green `&a%worth%` line.
The shipped format is `&#80FF00%worth%`. This setting does not change sell prices
or the separate Auction House listing lore. The Bedrock Sell compatibility
suppression described above still applies while that chest is open.

PacketEvents `2.13.0` is an optional runtime plugin dependency:

- Official release/source:
  `https://github.com/retrooper/packetevents/releases`
- Official development documentation:
  `https://docs.packetevents.com/introduction/development-setup/`
- Runtime plugin: `packetevents-spigot-2.13.0.jar`, installed by the server
  operator (not shipped with this repository)
- License: `GPL-3.0-only`

The listener sees every outbound packet on the connection thread, including
chunk, light and entity traffic, so it checks the packet type first and returns
before any player, Sell or Money lookup for anything other than the four
inventory packets below. The rendered line is cached per format and price text
in a bounded (1,024-entry) thread-safe cache, since the output depends on
nothing else; a changed format simply uses different keys.

Outbound window contents, set-slot, cursor and player-inventory packets receive
a cloned PacketEvents stack with exactly one non-italic green line such as
`$26.6K`. Inside AH, the GUI clone already contains the explicit configured
`Price`, `Seller`, `Time Left`, and `Worth` block, so its display-control
marker suppresses the additional standalone projection. Source Bukkit/Paper
items, lore, components, PDC, stacking and
equality are never mutated. AIR, Sell controls/private escrow data and
suppressed contexts receive no line. Outbound projection is also
suppressed whenever the internal Money service is absent, routing-conflicted,
failed, closing or otherwise not exactly `READY`.

Untrusted custom NBT traversal is bounded by depth, total nodes, collection
entries and key length and fails closed when exceeded. Creative inbound stacks
carrying Keyshop/escrow/control private markers are rejected; projection-only
markers and exact projected lines are stripped from a clone. If PacketEvents
is missing or protocol transformation fails, projection disables with bounded
diagnostics while `/sell` remains safe and server ItemStacks remain unchanged.
PacketEvents/Paper/Bukkit classes are compile-only and JAR verification rejects
accidental shading.

The Sell inventory has 45 native chest slots. Split/merged selections are
canonicalized to at most 45 escrow stacks. Ground pickup while the menu is open
uses ordinary free player-inventory capacity; those pickups count toward the
sale only if the player moves them into the selection. Native escrow has no
player source coordinates, while legacy escrow still requires unique 0-35
source slots. The separate 53-entry generic persistence-domain bound remains
defensive validation. Current bounds are 8 MiB per native
inventory journal, 1 MiB serialized bytes per escrow stack, 4 MiB per sale,
4,096 total item quantity, a configurable Money executor queue (default 4,096)
and receipt/outbox pages of at most 100.
Recovery retries automatically during startup/join and again on the next join
or `/sell`; `MANUAL_HOLD` always requires operator reconciliation. Live receipt
events are emitted only for a newly `APPLIED` durable completion. Durable
outbox sequence/identity decisions remain the authoritative replay and
at-most-once boundary; there is no unbounded process-lifetime receipt set.
Tune queue/shutdown/backup retention and validate expected peak Sell volume
before running a public server.

Packet projection is an advisory outer-Material value, not proof that a stack
passes destructive Sell eligibility. The Netty packet listener deliberately
does not call Bukkit or private HMAC code off-thread. It suppresses clearly
renamed items without Keyshop provenance shape and visible non-empty
container/bundle/projectile components. A stale or forged Keyshop-shaped packet
item can still show an advisory base line, but `/sell` performs the full
main-thread HMAC/current-template check and retains it. This avoids unsafe
thread crossover and never changes settlement.

The auction tax and listing-fee decision is final: both are exactly `$0`.
`AUCTION_TAX` and `auction_tax_sink` remain dormant schema-v1 compatibility
primitives only. No product flow uses them, and their presence does not imply
a fee.

Phase 5 supplies the complete AH backend and public product. Phase 6 supplies
`/rtp`, Phase 7 supplies operator tooling, and Phase 8 supplies the Money
leaderboard/scoreboard/profile projection plus category-first Settings.
Auction decisions and settlements are never Challenge inputs.

### Phase 7 economy operations

`plugins/ShotzokCore/economy-operations.yml` owns only operator permissions,
confirmation bounds, history page size, reason length, read rate limiting and
operator/player notification copy. It deliberately contains no SQL, repair,
fee, tax, Money route or Keys option. Missing/invalid required infrastructure
fails this module closed and does not silently recreate owner-removed unrelated
configuration.

Money commands:

```text
/money admin inspect <player>
/money admin history <player> [page]
/money admin add <player> <amount> <reason...>
/money admin remove <player> <amount> <reason...>
/money admin set <player> <amount> <reason...>
/money admin status
/money admin reconcile
/money admin confirm
/money admin cancel
```

Auction commands:

```text
/ah admin inspect <listing-id>
/ah admin history <player> [page]
/ah admin integrity
/ah admin holds [page]
/ah admin cancel <listing-id> <reason...>
/ah admin confirm
/ah admin abort
```

`/money admin`, `/money admin help`, `/ah admin` and `/ah admin help` render a
short header followed by one independently configurable MiniMessage line per
subcommand the sender is permitted to use. Optional topics such as
`/money admin help add` and `/ah admin help cancel` show only that command.
Known commands with the wrong number of arguments show only their own concise
syntax; unknown commands show one configurable error and the filtered overview.
This prevents wrapped mega-lines and does not reveal operator actions through
help or tab completion.

The one-time `config-migrations.admin-help: 2` migration makes a
`ConfigBackups` copy before adding the new help/action-button keys to an older
`economy-operations.yml`. Exact shipped version-1 technical copy is upgraded;
custom owner copy is preserved. Once version 2 is recorded, deliberately
removed required entries are not restored on reload and the operations module
fails closed with an actionable log.

The permissions default to operators and are intentionally split:

- `shotzokcore.money.admin.inspect`
- `shotzokcore.money.admin.adjust`
- `shotzokcore.money.admin.reconcile`
- `shotzokcore.auction.admin.inspect`
- `shotzokcore.auction.admin.cancel`
- `shotzokcore.auction.admin.integrity`

The `shotzokcore.money.admin` and `shotzokcore.auction.admin` parent nodes are
op-only conveniences. Do not grant either to ordinary ranks.

Names resolve only through verified local player history and online cache and
are suggested to authorized staff through tab completion. Exact known UUIDs
remain an exceptional ambiguous-name fallback but are omitted from normal help,
previews and Money inspection. There is no network/profile lookup. History is
newest-first, page-bounded and includes only safe actor/operation context.
Status and integrity responses are typed service snapshots; commands never
open SQLite.

`add`, `remove`, `set` and Auction `cancel` first render an exact preview with
clickable configurable `[CONFIRM]` and `[CANCEL]` components for players.
Console uses the short tokenless confirm/cancel commands shown above. The
store still creates a cryptographically unpredictable internal 144-bit token,
but it is never exposed in chat or required as command input. At most one
Money preview and one Auction preview exist per actor; a newer same-type
preview replaces the older one. Confirmation remains actor- and type-bound,
single-consumption and short-lived. Logout, disable, explicit cancellation and
expiry invalidate it. Replays, cross-type confirmation and the wrong actor
cannot apply it. The stable operation UUID/payload and balance/listing revision
preconditions remain unchanged. A reason is mandatory, NFC-normalized,
length-bounded and rejects control/surrogate characters. Audit metadata
contains the operation, actor identity/name, target and reason; it never
contains IP, authentication, webhook or secret data.

In-game Auction history/inspection shows a short presentation ID and resolved
local seller name. An authorized click on an ACTIVE row safely suggests the
full `/ah admin cancel <listing-id> ` command so staff only need to add a
reason. Console retains the full listing UUID because it has no clickable UI;
the complete UUID remains authoritative internally and in durable audit data.

Money `add`/`remove` post one balanced transaction between the player and
`admin_adjustments`. `set` captures the authoritative balance and projection
revision at preview, then compares both inside the same serialized SQLite
transaction. Any intervening `/pay`, `/sell`, AH settlement or other ledger
mutation returns `STALE_BALANCE` without entries, so no update is lost.
Setting the already-current amount performs a compare-only no-op and creates
no fake transaction. Strict `MoneyAmount` parsing and configured transaction
and balance limits still apply.

`add` and `remove` are not compare-and-set, so another posting can land between
preview and confirmation. The confirmation (`money-applied`) therefore prints
the balance read from the store in the same worker task right after the
adjustment committed, never the preview's `result`. If that read fails, the
optional `money-applied-balance-unknown` message (code default, `%player%`)
points staff to `/money admin inspect`. A `remove` or `set` that would leave
less than the bank tax still reserved for the player (only whole cents accrued
under the earlier time-weighted rule; collection-time tax reserves nothing) is refused at preview
with the optional `money-tax-reserved` message (code default; `%player%`,
`%balance%`, `%available%`, `%tax%`) instead of passing preview and failing at
confirmation with `INSUFFICIENT_FUNDS`. That reservation ends at the next tax
collection; the semantics of the debit itself are unchanged. The preview reads
the Bank snapshot first, which also collects a midnight tax that is already due.
Both messages are not in the shipped `economy-operations.yml`; an owner value
under `messages.<key>` replaces the code default.

Staff Auction cancellation is restricted to the exact `ACTIVE` listing and
revision shown in the preview. A successful commit appends an
`ADMIN_CANCELLED` transition and one moderation audit attempt, preserves the
authoritative item bytes/hash, creates exactly one normal `SELLER_RETURN`
delivery and only then removes the presentation-only RAM index entry. The
offline seller retrieves the item through existing Yours → Claimable; full
inventory and restart retain it. Cancellation never credits, debits or refunds
Money, never changes Keys, and never creates Challenge progress.

`holds` means quarantined/manual-recovery visibility. It is deliberately
read-only. Operators must never delete rows, grant a replacement item, release
a hold, cancel/refund a sold listing, edit a balance database, or run generic
SQL. `reconcile`/`integrity` never repair. For ambiguous state:

1. stop mutations affecting that subject;
2. capture status, inspect/history/integrity output and relevant bounded logs;
3. stop the server cleanly and preserve `money.db`, WAL/SHM if present, and the
   newest verified `backups/economy` copy before manual analysis;
4. if a result was `COMMIT_OUTCOME_UNKNOWN`, restart and prove the existing
   operation/listing outcome—never invent another operation UUID;
5. restore only through a separately reviewed offline recovery plan.

Rollback cannot selectively reverse a posted double-entry transaction or sold
Auction purchase. A compensating operation requires separate evidence and
approval; the Phase 7 commands intentionally provide no generic compensation,
force repair, hold release, row deletion or sold-listing refund.

### Phase 7 release verification

Phase 7 has focused suites for operator persistence, domain rules, routing,
confirmation tokens and the known-player registry, on top of the full
regression suite. A local Java 25 / Purpur 1.21.11 acceptance run with
disposable accounts exercised actor-bound add/remove/set previews,
duplicate-token rejection, an atomic stale-`set` rejection, a no-op `set`,
bounded history/status/reconciliation, ACTIVE Auction inspection and
cancellation, a full-inventory retained claim with later exact reclaim, a
public purchase, refusal to cancel a SOLD listing, and holds/integrity output.
Money reconciled `HEALTHY` and Auction integrity reported zero violations; a
restart preserved balances, terminal listing/delivery state and
deduplication, and left Challenge and ExcellentEconomy Keys data unchanged.

That adversarial run found a release-blocking integrity edge:
`STALE_BALANCE` is a valid durable rejection with no ledger entries, and the
integrity checker did not recognize it, so the ledger would have failed closed
on the next startup after a correctly rejected admin `set`. The checker now
recognizes that terminal state, and a focused reconciliation/restart
regression test covers it.

### Phase 8 player Money projection and Settings

Phase 8 adds a read-only presentation projection; it is not another ledger.
`MoneyService.topPlayerBalances(limit)` performs one prepared, bounded SQLite
query on the existing serialized Money worker. It returns only ACTIVE PLAYER
accounts with a positive exact-cent balance, ordered by balance descending and
UUID bytes as the deterministic tie-break. System accounts and zero balances
never enter the result.

`MoneyPresentationService` keeps immutable bounded snapshots for UI use:

- top-list and per-player balances have a configurable TTL and refresh cadence
  under `settings.yml -> money-presentation`;
- refreshes are single-flight, queue through `MoneyService`, and are discarded
  when Money is not `READY`;
- confirmed `/pay`, Sell, AH, and Bounty mutations force a post-commit player
  and leaderboard refresh; an older in-flight read is followed by a fresh read
  so it cannot keep a pre-mutation value projected;
- PlaceholderAPI reads RAM only. A missing or stale value produces an empty
  line and schedules a bounded refresh; it is never rendered as `$0`;
- names come only from local server history/current joins, with a UUID-prefix
  fallback. There is no Mojang/network profile lookup.

`leaderboards.yml` includes `money` (`SHOTZOK_MONEY`) at default slot `13`.
It uses the same exact integer-cent compact formatter as Sell/Auction.
`profile.yml` adds a Money item at slot `12`; migrating an older file uses the
bundled slot when it is free and otherwise the first free slot. It offers
`%money%`, `%money_exact%`, and `%money_compact%`. Profile refresh callbacks
are bound to the same viewer, target UUID, open inventory holder, and session.
Unavailable/loading copy is configurable and never resembles an authoritative
zero.

The existing single `%shotzokcore_*%` PlaceholderAPI expansion exposes:

```text
%shotzokcore_scoreboard_money_line%
%shotzokcore_scoreboard_kills_line%
%shotzokcore_scoreboard_deaths_line%
```

Each line is gated independently by its matching setting and by the master
`scoreboard` preference. Kills uses the vanilla `PLAYER_KILLS` statistic and
Deaths uses `DEATHS`. The original server's TAB config refreshed these lines
once per second; toggling the master scoreboard uses the configured TAB on/off
commands and does not hard-depend on TAB.

`/settings` is category-first on both supported surfaces. Modern Java sees a
category overview Dialog, then a dedicated category view with Back. Legacy and
Bedrock clients receive the equivalent custom-holder chest flow. The chest
handler cancels top-inventory clicks/drags, validates all configured slots,
and never uses title matching. Dialog callbacks are one-use and bound to the
player plus the current generation, so reload/reopen invalidates stale
callbacks.

`scoreboard-money` defaults on. `receive-payments` is now a normal
`PlayerSettings` key in the Economy category, backed by the same existing
`UUID.receive-payments` value used by `/paytoggle` and `/pay`. There is no
duplicated preference. Writes are serialized and an unsuccessful atomic file
replacement rolls the effective cached choice back only if no newer choice
has superseded it. The Phase 8 config migration is one-time/additive, removes
the proven legacy fallback slot-`0` artifact, and thereafter treats Settings
definitions/categories and profile/leaderboard entries as owner-managed.

The post-Phase-8 additive migration changes only the exact generated
Scoreboard order from Phase 8. The default order is Master, Keys, Money,
Kills, Deaths, Playtime, and Ping; owner-custom entries remain preserved.

### Economy UI text syntax

Auction, Sell, player Money, economy-operations/help, and their new Money UI
copy accept either MiniMessage (`<green>Text</green>`) or normal ampersand
formatting (`&aText`, `&lBold`, `&r`, and `&#RRGGBB`). A recognized
MiniMessage tag selects MiniMessage for that entire string; otherwise the
ampersand parser is used. Mixing both syntaxes in one string is intentionally
unsupported and ampersand sequences remain literal in a MiniMessage string.
Unrecognized ampersands remain visible text. Dynamic player names, reasons,
queries and other placeholders are inserted as literal Components after the
configured template is parsed, so they cannot inject either formatting
syntax. Section-sign formatting is not accepted as a config substitute.

### Phase 2 release verification

Phase 2 has a focused Sell/Money-fault/Keyshop/packet test gate in addition
to the full suite. Gradle's JAR check verifies that every compiled project
class, Xerial's JDBC driver/service and its SQLite native entries are present,
and that no Paper, Bukkit or PacketEvents API classes are shaded.

The local Java 25 / Purpur `1.21.11` acceptance run checked that:

- ExcellentEconomy registered only exact `keys`;
- the authority guard passed, ShotzokCore Money reached `READY`, and the
  startup reconciliation was `HEALTHY` with zero mismatches;
- Vault had no Economy provider and both `/money` and
  `/excellenteconomy:money` were unknown;
- Sell sold only on a Paper `PLAYER` close reason, an explicitly named stack
  was rejected without loss, and one stone completed for exactly `$0.01`;
- PacketEvents added the `$0.01` line only to the outbound clone, while the
  authoritative inventory contained no projected lore or marker;
- a graceful `stop` closed the Money ledger after draining all accepted work.

A separate fault-injection run used a temporary test-only plugin that credited
the player between prepare and settlement and filled the just-escrowed source
slot. Settlement was rejected at the configured balance cap, the full
inventory retained the claim, reconnect restored exactly one stone, and SQLite
reached terminal `RETURNED` without another receipt or Sell credit. Test-only
overrides (offline mode, RCON, a one-cent Money limit) were removed afterward.

### Phase 4 release verification

A two-player local acceptance run checked that a 100-stone `/sell` funded
exactly `$1.00`; `/balance` and `/money` displayed `$1.00`; a `$0.25` payment
produced exact `$0.75` / `$0.25` balances; insufficient funds and self-pay
changed nothing; `/paytoggle` rejected and then re-allowed payments; the
online-only policy rejected a disconnected recipient; and a final `$0.01`
payment converged to `$0.74` / `$0.26`. Challenge state stayed unchanged
across every payment command. A restart retained both balances and the
recipient's rejecting preference, and no payment was replayed. ExcellentEconomy
registered only `keys`, existing Keys balances were unchanged, and
`excellenteconomy:money` remained unknown. (These figures predate the Bank
payment tax, which now applies to `/pay`.)

### Phase 5A release verification

The Phase 5A suite includes a randomized lifecycle test that runs 2,500
list/buy/cancel/expire/deliver/replay actions against a trusted reference
model. A three-boot local acceptance run checked that:

- a 100-stone `/sell` funded the buyer with exactly `$1.00`;
- three exact main-hand stacks survived escrow plus restart as ACTIVE
  listings;
- one purchase committed exact `$0.75` buyer / `$0.25` seller balances, zero
  tax/fee, one SOLD state, one pending delivery and one seller notification;
- a full buyer inventory retained the item until a slot was free, then
  reconnect delivered it once; a second reconnect did not duplicate it;
- seller cancellation and expiration each retained their exact item with a
  full inventory, then reclaimed it once after space became available;
- final reconciliation reported `healthy=true`, three listings, three
  terminal deliveries and zero violations;
- buyer and seller Challenge snapshots stayed identical across every auction
  action and restart, and ExcellentEconomy Keys data was unchanged.

That review found and fixed two Paper/edge-time defects before release: the
effective default `ITEM_NAME` was initially mistaken for an explicit rename,
and an extreme expiration cutoff could overflow or create a future-dated
claim. Focused tests now cover both.

## Build And Deploy

Prerequisites:

- Gradle available as `gradle`
- JDK 25 for compilation (there is no Gradle wrapper)
- Java 25 to run the server

Run a clean build and all tests:

```powershell
gradle :shotzok-core:clean :shotzok-core:test :shotzok-core:build
```

Run only the unit tests:

```powershell
gradle :shotzok-core:test
```

The finished artifact is:

```text
shotzok-core/build/libs/shotzok-core-<version>.jar
```

Before copying, make sure the server is fully stopped. Never overwrite a loaded plugin JAR.

Copy the built JAR to a local test server:

```powershell
Copy-Item -Path "shotzok-core/build/libs/shotzok-core-*.jar" -Destination "test-server/plugins/ShotzokCore.jar" -Force
```

The Gradle build also verifies that every compiled class is present in the
final JAR.

Use a full server restart after:

- adding new commands
- changing Java logic
- changing plugin dependencies
- replacing the jar

Module reload commands are only for YAML changes supported by that module. Do not use `/reload`, PlugMan, or hot-unload tools for ShotzokCore.

Economy-facing YAML can be reloaded independently with:

- `/ah reload` for `auction-house.yml`
- `/sell reload` for `sell.yml`; this also refreshes `/worth` catalogue views
  and the packet-only global worth projection
- `/bounty reload` (or either public Bounty alias) for `bounties.yml`
- `/worth reload` for `worth.yml`

Each command requires its matching `shotzokcore.<module>.reload` permission,
which defaults to operators. A candidate config is fully parsed and validated
before it replaces the active immutable snapshot. Invalid files leave the old
snapshot active. Financial modules refuse reload while a transaction,
playerdata durability step, bounty settlement or Auction transition is in
progress. Changing a module's `enabled` state still requires a full restart.
`economy.yml` and database/routing authority are intentionally restart-only.

## Local Test Server

Path: `test-server`

The repository ships only the start scripts and `README-LOCAL.txt` for this
folder; it does not ship a server jar, worlds or plugin jars. The original
local server ran Purpur 1.21.11. Download a Paper or Purpur 26.x build
yourself, save it as `server.jar`, accept the Minecraft EULA, and install the
integrations you need into `test-server/plugins/`.

Support plugins used alongside ShotzokCore on the original server:

- PlaceholderAPI
- LuckPerms
- DeluxeMenus
- NightCore (runtime library for the ExcellentCrates/ExcellentEconomy plugins; not a ShotzokCore build dependency)
- ExcellentCrates
- ExcellentEconomy (Keys currency)
- PacketEvents `2.13.0` (packet-only worth, countdowns, anti-ESP, sign input)
- TAB
- Vault API compatibility layer (`VaultUnlocked`); no Economy provider is registered after the cutover
- FastAsyncWorldEdit (region selection for RTP portals, AFK areas and double jump)
- ViaVersion
- LiteBans (optional; Mod Panel punishments)

Every integration is declared optional in `paper-plugin.yml`; a missing one
disables only the features that depend on it (for example, Keys features need
ExcellentEconomy and the packet-only features need PacketEvents).

## Configuration And Migration

Live configs are created under:

```text
plugins/ShotzokCore/
```

Main config files:

- `startup-banner.yml` - optional successful-startup console banner, colors, layout and `%version%`/`%boot_ms%` placeholders. Existing owner lines are loaded as-is and never defaults-merged.
- `economy.yml` - strict Money database, limits, executor, WAL, integrity and backup infrastructure.
- `sell.yml` - strict complete per-Material sell-price catalogue, Sell GUI copy, per-message delivery modes and sounds.
- `settings.yml` - `/menu`, `/settings`, scoreboard preference defaults.
- `homes.yml` - homes GUI, limits, locked home upsell, teleport timing.
- `spawn.yml` - `/spawn` location, warmup, cooldowns.
- `advancement-keys.yml` - active Advancement Key rewards and ignored advancements. When it is missing, it is created once: from a live legacy `advancement-xp.yml` using `max(1, round(XP / 10))` if one exists, otherwise (a fresh install) from the reviewed table bundled in the JAR.
- `advancement-xp.yml` / `advancement-xp-messages.yml` - preserved legacy owner configuration; no active Level or Rebirth product reads these rewards.
- `leaderboards.yml` - leaderboard menu colors/text/items.
- `keyshop.yml` - tag colors, suffixes/tags, gear, prices.
- `profile.yml` - `/profile` GUI.
- `rules.yml` - `/rules` category GUI.
- `links.yml` - `/store`, `/discord` and `/website`.
- `guide.yml` - `/guide` content and the first-join welcome message.
- `update-book.yml` - the "What's new" book shown on join and by `/whatsnew`; ships disabled.
- `broadcast.yml` - standalone broadcast GUI, presets, messages, and sounds.
- `ranks.yml` - `/rank` and `/ranks` GUI content, rank perks, `/creator` and `/checkrank`.
- `kill-rewards.yml` - PvP key rewards, ranked rewards, and anti-farming limits.
- `challenges.yml` - strict sell-material definitions, fixed Money targets, Key rewards, selection/consumer/database limits, GUI copy and sounds.
- `tpa.yml` - TPA key cost, expiry, cooldown permissions, messages, sounds, and both confirmation GUIs.
- `afk-rewards.yml` - WorldEdit AFK regions, personal rewards, timing and feedback.
- `reports.yml` - `/report`, `/bug`, staff review, cooldowns, categories, local storage and webhook routing.
- `vanish.yml` - persistent staff vanish feedback, read-only container title, and sounds.
- `events.yml` - event-builder defaults, GUI text, thick world themes, messages, and sounds.
- `double-jump.yml` - regional double-jump strength tiers, permissions, cooldown, sound, and particles.
- `maintenance.yml` - maintenance mode and MOTD.
- `mod-panel.yml` - moderation panel.
- `admin-panel.yml` - Admin Panel UI, policy, messages, sounds, menus, and safe command configuration. Authentication records are not stored here.
- `rtp-portals.yml` - shared `/rtp` and portal targets, safety, cooldown persistence, copy and sounds, plus the `anti-esp` block.
- `money-commands.yml` - `/balance`, `/pay`, `/paytoggle` limits, messages and sounds.
- `economy-operations.yml` - staff `/money admin` and `/ah admin` permissions, confirmation bounds and copy.
- `auction-house.yml` - Auction House limits, durations, GUI, search aliases and sounds.
- `worth.yml` - `/worth` catalogue GUI, aliases, messages and sounds.
- `bank.yml` - Bank GUI, physical cash, bank and payment tax, dupe review and its webhook.
- `money-shop.yml` - Money Shop products, unit prices, GUI and sounds.
- `bounties.yml` - Bounty limits, attribution policy, GUI, input and sounds.
- `free-keys.yml` - Free Keys player text and admin menu layout (campaign data lives in `data/free-keys.yml`).
- `discord.yml` - optional Discord bot (startup-only; ships disabled). See `DISCORD.md`.
- `analytics.yml` - staff analytics collection, retention, dashboard and report templates.

`paper-plugin.yml` is packaged into the JAR and declares the plugin bootstrap, optional integrations, and permission defaults. It is not copied as an editable live config. Changes to it require a rebuild, JAR replacement, and full restart.

Config migration copies missing safe defaults into existing configs and creates backups under:

```text
plugins/ShotzokCore/backups/configs/
```

Admin authentication is the exception: its runtime-only schema is stored under
`plugins/ShotzokCore/data/private/admin-auth.yml`. One-time legacy migration
backups are verified under
`plugins/ShotzokCore/data/private/backups/admin-auth-migration/`, never under
the owner-facing config-backup directory.

Migration behavior is intentionally conservative:

- Known old defaults can be upgraded to newer values.
- Missing scalar safety options are added.
- Owner-managed entries are preserved exactly, including deliberate deletions.
- A new leaf inside an owner-managed root uses a one-time config-version
  migration. The version boundary distinguishes "not received yet" from
  "the owner removed it after migration".
- Keyshop items, level rewards, main-menu buttons, report categories, and similar configurable collections are not resurrected just because they exist in the bundled defaults.
- A malformed or unwritable config logs a warning instead of silently discarding the live file.

Most text supports legacy `&` color codes. Command strings generally run from console and support documented placeholders such as `%player%`. Never place secrets in a public repository. Reports support environment variables specifically so Discord webhook URLs can remain outside `reports.yml`.

The startup banner is emitted only after ShotzokCore Money reaches `READY`, its
startup integrity report is healthy, and the latest authority-routing report is
`SAFE`. It is therefore intentionally absent during a fail-closed or interrupted
startup. Set `startup-banner.yml -> enabled` to `false` to hide it. The banner is
presentation only and performs no health checks, database work or network I/O.

## Player-Facing Commands

ShotzokCore normalizes its player command roots to lowercase before routing. Uppercase variants such as `/TPA`, `/Guide`, `/CHALLENGES`, and `/KEYSHOP` work the same as lowercase commands.

- `/menu` - main server menu.
- `/settings` - player settings.
- `/ignore <player>` - persistently block that player's voluntary social
  interactions toward you, including public chat, private messages, TPA,
  TPAHere and player payments.
- `/unignore <player>` - remove that persistent social block.
- `/nightvision`, `/nv` - toggles the same durable Night Vision preference.
- `/home` - homes GUI.
- `/spawn` - teleport to spawn.
- `/leaderboards`, `/leaderboard`, `/lbs` - leaderboard menu/top GUIs. The
  ranking view uses a 54-slot chest: player entries occupy slots `0-44`, while
  Previous, the viewer's own position and Next live in the sixth row at `45`,
  `49` and `53`. Both arrows stay visible on every page and invalid directions
  are inert.
- `/sell` - secure item reservation GUI and exact Money settlement.
- `/sell history` - newest-first paginated history of the player's durable
  completed Sell receipts.
- `/balance`, `/money` - exact own balance; exact known-player lookup requires
  `shotzokcore.money.balance.others`.
- `/pay <player> <amount>` - atomic player Money transfer; the Bank payment tax (3% by default) is deducted from the amount the recipient receives.
- `/worth [item]`, `/prices` - read-only Sell price catalogue or a single price lookup.
- `/ah`, `/auction` - Auction House browse/search; `/ah sell <price>` lists the main-hand stack; `/ah <player>` filters by seller.
- `/bank`, `/deposit [bills|all]`, `/withdraw [amount|all]` - Bank menu and physical cash.
- `/bounty`, `/bounties` - browse bounties; `/bounty add [<player> <amount>]` places one.
- `/paytoggle` - durably accept or reject incoming player payments.
- `/keyshop`, `/keys` - cosmetics and gear shop.
- `/shop` - three-row Key Shop / Money Shop selector.
- `/moneyshop` - Money commodity shop with repeat purchases.
- `/profile` - own profile.
- `/rules` - server rules.
- `/store` - clickable store link.
- `/discord` - clickable Discord link.
- `/website` - clickable website link (`links.website.url`) with actionbar and sound.
- `/discord link`, `/discord unlink` - link or unlink a Discord account when the Discord bot is enabled.
- `/guide`, `/help` - opens the same clickable getting-started GUI for new players.
- `/whatsnew`, `/updates`, `/changelog` - reopens the current update book while it is enabled (chat on Bedrock).
- `/whatsnew review` - write a review of the current update (dialog, or a chat prompt on Bedrock); also the `[Write a review]` link in the book.
- `/rank`, `/ranks` - shows the Survival+ rank perks GUI.
- `/checkrank` - shows the player's current LuckPerms rank and, for a temporary rank, its remaining duration.
- `/creator` - shows the configurable Creator rank requirements and application instructions.
- `/challenges`, `/challenge`, `/challanges`, `/challange` - opens the five sell-earnings daily Key Challenges.
- `/vanish` - opens the persistent staff vanish ON/OFF menu; `on`, `off`, and `toggle` remain available for direct commands.
- `/event` - joins the active event while its configured join window is open.
- `/event leave` - safely leaves before combat; during `LIVE` it counts as a forfeit/elimination.
- `/event spectate` - permission-gated staff spectating inside the active event world; running it again or `/event leave` returns safely.
- `/event status` - shows the active event phase, player count, and join countdown.
- `/tpa` - opens the dialog request composer with player-name input and a TPA/TPAHere direction switch; unsupported clients receive a chest fallback.
- `/tpa <player>` - directly prepares a request to teleport to another player; the requester pays the configured Keys cost (free in the shipped config) after final acceptance.
- `/tpahere <player>` - request that another player teleports to the requester; the requester still pays.
- `/tpaccept [player]`, `/tpdeny [player]` (alias `/tpadeny`) - accept or deny the active incoming teleport request.
- `/tpacancel` (alias `/tpcancel`) - withdraw the teleport request you sent.
- `/freekeys` - claims the active Free Keys promotion when its configured eligibility rules pass.
- `/report <player> [details]` - report a player; dialog-capable clients receive the full form.
- `/bug [details]` - submit a server bug; an empty initial argument is allowed because the dialog/fallback collects the category and details.
- RTP portals - walk into configured portal regions to random teleport.

## Admin Commands

- `/money admin inspect <player-or-uuid>`
- `/money admin history <player-or-uuid> [page]`
- `/money admin add|remove|set <player> <amount> <reason...>` followed by clickable Confirm/Cancel actions; `/money admin confirm` and `/money admin cancel` are the console-safe fallbacks.
- `/money admin status`
- `/money admin reconcile` (read-only; never repairs)
- `/ah admin inspect <listing-uuid>`
- `/ah admin history <player-or-uuid> [page]`
- `/ah admin integrity`
- `/ah admin holds [page]` (read-only quarantined/manual-hold visibility)
- `/ah admin cancel <listing-id> <reason...>` followed by clickable Confirm/Cancel actions; `/ah admin confirm` and `/ah admin abort` are the console-safe fallbacks.
- `/sell reload`, `/ah reload`, `/worth reload`, `/bounty reload` - economy YAML reloads (see Build And Deploy)
- `/bank reload`, `/moneyshop reload`
- `/dupe` - cash duplication case queue (see Bank, Physical Cash And Dupe Review and `BANK-CASH.md`)
- `/settings reload`
- `/home reload`
- `/spawn set`, `/spawn entityexit set|disable`
- `/spawn reload`
- `/tpa reload`
- `/vanish reload`
- `/discord reload`, `/discord bot status|restarting|normal` (Discord bot)
- Advancement Key rewards, legacy AdvancementXP messages, and leaderboards are
  restart-only; no public Advancement config reload command is registered.
- `/keyshop reload`
- `/profile reload`
- `/rules reload`
- `/maintenance reload`
- `/modpanel reload`
- `/adminpanel reload`
- `/guide reload`
- `/whatsnew reload` - reloads `update-book.yml`; an invalid file keeps the previous book.
- `/whatsnew preview` - opens the book regardless of `enabled`, the schedule and read state, without marking it read.
- `/whatsnew reviews [page]` - lists saved update reviews in chat, newest first.
- `/analytics [today|yesterday|7d|30d]` - staff analytics summary in chat (default 7d; `shotzokcore.analytics.view`).
- `/analytics player <name>` - one player's first/last seen, sessions and playtime (`shotzokcore.analytics.view`).
- `/analytics reload` - reloads `analytics.yml`; an invalid file keeps the previous settings (`shotzokcore.analytics.admin`).
- `/analytics mark <label>` - adds an update/outage marker to the analytics timeline (`shotzokcore.analytics.admin`).
- `/ranks reload`
- `/challenges reload`
- `/challenge admin` - opens the Challenge recycle-pool editor.
- `/event admin` - opens the event administration menu.
- `/event admin create` - creates a new event preset draft.
- `/event admin saved` - manages reusable saved event presets.
- `/event admin kits` - creates and edits reusable event kits.
- `/event admin tournament` - selects three saved events for one tournament flow.
- `/event admin stop` - opens the stop confirmation for the active event.
- `/event admin status` - shows the active event status.
- `/event admin reload` - reloads `events.yml`, presets, and kits.
- `/reports` - open the staff report queue.
- `/reports assign <id> [staff]`
- `/reports status <id> <OPEN|INVESTIGATING|RESOLVED|REJECTED>`
- `/reports note <id> <note>`
- `/reports reload`
- `/afkarea create <name>` - save the current WorldEdit/FAWE cuboid as an AFK area; `/afkareas` is an alias.
- `/afkarea delete <name>`
- `/afkarea list`
- `/afkarea reload`
- `/broadcast reload`
- `/broadcast gui`, `/bcast gui`
- `/broadcast <message>`, `/bcast <message>`
- `/adminwipe <online-player> confirm`
- `/rankpurchased [online-player]`
- `/keyspurchased [online-player]`
- `/rtp`
- `/rtpportal create <id> <target-world> [size]`
- `/rtpportal delete <id>`
- `/rtpportal list`
- `/rtpportal reload`
- `/doublejump create <id>`
- `/doublejump delete <id>`
- `/doublejump list`
- `/doublejump reload`

Useful admin helpers:

- `/home admin <player>`
- `/keyshop admin grant <player> <item-id>`
- `/keyshop admin revoke <player> <item-id>`
- `/keyshop admin equip <player> <item-id>`
- `/keyshop admin unequip <player> <item-id>`
- `/maintenance on`
- `/maintenance off`
- `/adminpanel`
- `/adminpanel lock`

## Main Menu, Pause Screen And Context Navigation

The pause screen opens the same command routes as `/menu`.

The configurable default main menu includes:

- Profile
- Rules
- Homes
- Guide
- Spawn
- Auction House
- Challenges
- Ranks
- Leaderboards
- Key Shop
- TPA
- Settings
- Sell
- Random Teleport
- Bank

Buttons are intentionally compact to match the vanilla/Lunar menu style.

`/guide` is also a GUI. Its default buttons cover the main server menu, spawn, homes, Challenges, rules, the `/shop` selector and TPA so new players can reach the major systems without reading chat commands. A player whose Bukkit profile has never joined before receives the configurable `/guide` actionbar repeatedly for their first 60 seconds online; returning players never start this reminder.

The pause-screen menu reads the same `main-menu.buttons` section from `settings.yml` during bootstrap. That section is owner-managed: removed or reordered buttons are not restored from bundled defaults, so `/menu` and the pause-screen button stay aligned after restart.
Buttons for retired features (quests, levels/AXP/rebirth, `/alt`) are dropped
by the one shared `MainMenuService.isRetiredMenuCommand` filter on `/menu`, its
chest fallback and the pause-screen dialog alike; the bootstrapper used to keep
its own copy, which missed the `/alt` retirement.

Context is retained when one menu opens another:

- `/menu -> Guide/Ranks/Challenges` returns to `/menu`.
- Guide, Rules and Profile opened from `/menu` return there on Escape through
  the shared `EconomyUiNavigation.returnAfterPlayerClose`: only a genuine
  player close counts, so page switches, Back/Close buttons, guide command
  buttons, death and disconnect never trigger a second reopen, and no
  per-player suppression flag exists to go stale. Back and Close perform a
  plugin close and then open `/menu` themselves.
- Leaderboard and Challenge pages use explicit return targets instead of blindly running a fixed command.
- Direct commands close normally instead of unexpectedly reopening `/menu`.
- `/menu -> Auction House` retains its origin through search, filters, pages,
  Yours and confirmation screens; only a genuine outer player close returns
  to `/menu`.
- `/menu -> Sell` preserves Esc-to-submit. It returns only after the sale is
  durably complete, safely rejected/returned, or closed empty. Ambiguous or
  MANUAL_HOLD recovery never opens another menu early. The Auction Sell button
  returns to its Auction browse context instead of jumping to `/menu`.
- The internal context arguments are not player features and should not be exposed in help text.

## Settings

`/settings` opens a category overview first. Selecting a category opens a
dedicated settings view; Back returns to the overview. Supported modern Java
clients use native Dialogs, while legacy Java and Bedrock use an equivalent
custom-holder chest fallback.

Default categories and toggles:

| Category | Toggles |
| --- | --- |
| Chat | Public chat, private messages, advancement messages, death messages |
| Notifications | AdvancementXP feedback, passive key reward notification |
| Visuals | Night vision |
| Scoreboard | Master scoreboard, Keys, Money, Kills, Deaths, Playtime, Ping |
| General | Hostile mob spawning, hostile mob targeting, phantom targeting, Challenge auto-claim |
| TPA | Auto accept, all TPA messages, outgoing confirmation, incoming confirmation, receive TPA, receive TPAHere |
| Economy | Receive Payments (same preference as `/paytoggle`), Payment Chat Messages, Sell Earnings as Cash, Auction purchase confirmation, sounds and sold notifications, Shop and Auction payment source |

Category labels, order, icons, lore, Dialog titles/buttons and chest slots are
owner-configurable. The Dialog and chest implementations both use a dedicated
category view rather than expanding every setting into one long screen.

Important setting behavior:

- Permission-gated settings display `LOCKED` when unavailable.
- Night vision uses a genuinely infinite potion effect on both Java and Bedrock clients. `/nightvision` and `/nv` toggle the same durable preference as the Settings UI. It is reapplied one tick after joining, after respawning, or when reloading settings so login effect synchronization cannot clear it. When a totem, milk, a command, another plugin, or expiry removes Night Vision, the enabled preference restores it on the next tick, after the removal finishes. The restore rechecks the current preference and skips offline/dead players or an effect already restored elsewhere; turning `/nv` off remains authoritative. Other potion effects and cancelled removals are untouched. With the preference off, join, respawn, `/nv` and `/settings reload` remove only the Settings effect itself (infinite, amplifier 0, ambient, no particles, no icon); a brewed Night Vision potion or another plugin's grant is left alone.
- Death and advancement messages are rebroadcast by Settings to players whose preference allows them. A vanished player's death or advancement is never rebroadcast, and deaths in a managed event world are left to the Events module's own announcements. Both checks read false when Vanish or Events is disabled.
- The Challenge auto-claim permission unlocks its personal toggle; the permission alone does not switch auto-claim on.
- Passive key notifications are available only when the configured rank permission is present.
- Turning mob targeting off blocks every Bukkit mob from targeting that player, including conditionally aggressive mobs. Existing targets are cleared, while dedicated anger/target events cover Wardens, slimes, and zombified piglins. A vanished player is never a mob target, whatever the saved preference, and the preference is not changed.
- Named/persistent mobs follow the same targeting and damage rules as unnamed mobs.
  Denied targets and blocked hits also clear an already-held target and stop its
  current path. Damage protection resolves Paper's causing entity, covering
  indirect attacks such as mob-owned fangs/clouds, with the direct mob/projectile
  shooter fallback retained. Player-attributed attacks and environmental damage
  are not reclassified as mob attacks. This is not global invulnerability.
- Turning mob spawning off blocks configured hostile natural/patrol/reinforcement spawns near that player. Spawners, eggs, custom spawns, and unrelated players are not globally disabled.
- While a player is vanished, the same nearby mob-spawning policy is temporarily treated as disabled. Unvanishing restores the player's saved Mob Spawning preference without overwriting it.
- Scoreboard sub-toggles are exposed through ShotzokCore placeholders. `settings.yml` controls the line text and compact value formatting.
- The top-level scoreboard toggle can optionally dispatch configured console commands for TAB or another scoreboard provider.
- Ignore lists are one-sided and UUID-based. They survive renames and restarts;
  unknown names are never materialized as new offline accounts. Blocking is
  centralized for public chat viewers, private-message targets, TPA/TPAHere
  targets and `/pay` recipients. Gameplay systems such as bounties are not
  reclassified as social messages.
- Threading of `data/settings/data.yml`: the public chat filter runs on the
  async chat thread, and Bukkit's YAML tree is not thread-safe. Every ignore
  list is therefore indexed into memory whenever the file is loaded, and ignore
  lookups never read the YAML; a settings lookup that misses the cache reads it
  only under the service's data lock, which every write also takes. Before, a
  chat-thread read racing a main-thread write could cache a wrong (empty) ignore
  list that was later written back to disk.
- `/settings reload` first waits (up to 5 seconds) for writes already queued on
  the settings I/O thread, then re-reads `data.yml`. If the queue does not drain
  in time the newer in-memory state is kept and the file is not re-read (a
  console warning says so); only `settings.yml` is reloaded then.

The category layout and order are configured under `settings-categories`.
Join/leave announcements are globally disabled and no longer have a player
preference. The reviewed category-layout migration removes the former default,
definition and Chat membership from recognized shipped layouts; custom owner
layouts remain protected, while the retired key is ignored by every UI.

## Homes

Default home limit is `3` (`limits.default` in `homes.yml`).

Higher limits come from `limits.permission-limits`. The shipped `homes.yml`
grants `9` homes with:

```text
shotzokhomes.limit.9
```

`paper-plugin.yml` also declares `shotzokhomes.limit.5`, but the shipped
`homes.yml` has no rule for it; add a `permission-limits` entry if you want to
use it.

Locked extra homes still show in the GUI as locked. Clicking a locked home sends the configured store link in chat and actionbar.

Homes that were created while a player had a higher rank limit remain visible,
teleportable, renameable and deletable after that rank expires. The current rank
limit gates empty slots, not stored homes: deleting an over-limit home therefore
locks that slot again. Existing ex-rank players regain access automatically from
their unchanged home data; no player-data migration is needed.

Home teleport behavior:

- warmup defaults to 5 seconds
- movement cancels only at a distance of at least one full block from the warmup start
- real damage cancels the warmup, so `/home` cannot be used to escape a fight
  (`teleport.cancel-on-damage`, code default `true`; the actionbar text is
  `messages.teleport-cancelled-damage`, code default "Teleport cancelled
  because you took damage"). Neither key is in the shipped `homes.yml`.
- success message is actionbar, not chat
- instant teleport permission: `shotzokhomes.teleport.instant`

Homes, spawn, TPA/TPAHere and RTP share `TeleportMovement`: a three-dimensional
distance of at least 1.0 block from the original warmup position cancels. Small
steps across a block boundary and looking around do not cancel. Several small
steps still cancel once that original one-block radius is reached; the anchor
does not reset on each movement packet. World changes remain cancellation events.
The same class holds the one damage rule, `damageCancelsWarmup`: all four
listen at `MONITOR` with `ignoreCancelled`, and only a hit whose final damage is
above zero counts. A cancelled hit, a snowball or egg, or damage another plugin
reduced to zero never cancels a warmup. (TPA used to listen at NORMAL priority
and cancel on those; homes and spawn used to ignore real damage.)

Homes and spawn move the player through `DestinationTeleport`, never a
synchronous `Player#teleport`. A home is often in a chunk nobody has loaded, and
a synchronous teleport loaded (or even generated) it on the server thread - the
tick spike players felt on `/home`. When a warmup starts, the destination chunk
is requested with `getChunkAtAsync` and held by a plugin ticket in the shared
`ChunkTicketRegistry`; movement, damage, quit, disable and completion all
release it. When the warmup ends the move is `Player#teleportAsync`, so even a
lost preload race never loads on the server thread. Success feedback, sound and
the cooldown are applied only when Paper confirms the move; a `false` result or
an exception shows `teleport-failed` and sets no cooldown, exactly as before.
Until the result arrives the player is "in flight" and a second `/home` or
`/spawn` gets `teleport-already-pending` (the synchronous path achieved the same
by setting the cooldown in the same tick). Instant-permission and zero-warmup
teleports skip the preload and go straight to `teleportAsync`. Admin
"teleport to a player's home" uses the same path.

TPA and the Admin Panel "teleport to player" deliberately keep the synchronous
teleport: their destination is an online player's current position, whose chunk
is loaded by definition, so there is nothing to load. TPA's charge-then-refund
sequence and the Admin Panel's reopen-after-teleport both depend on the move
finishing in the same tick.

Homes use the shared Settings client rule for Dialog versus chest (Floodgate,
Geyser, the `settings.yml` Bedrock name prefixes, the global dialog switch and
the dialog protocol floor), exactly like TPA, reports and the Admin Panel.
`homes.yml client-support.dialogs.enabled: false` still opts Homes out of
Dialogs; `client-support.dialogs.minimum-protocol` in `homes.yml` is no longer
read. A Dialog that fails to open falls back to the chest menu.

Each player's homes live in `data/homes/<uuid>.yml` and every change is written
atomically (temporary file, fsync, atomic rename). A file that cannot be read or
parsed is never treated as "no homes": it is moved to
`<uuid>.yml.corrupt-<millis>`, a SEVERE line is logged, and that player's homes
stay unavailable for the rest of the session - `/home` and the menus answer
with `messages.storage-unavailable` (code default text) and every change is
refused, so a new `/home set` cannot replace the old homes. A failed save
rolls the in-memory change back and shows the same message. Staff repair by
fixing the quarantined file and renaming it back before the next restart, or
by resetting the player's homes.

## Spawn

`/spawn` uses similar teleport logic to homes:

- warmup
- movement cancel at least one full block from the warmup start
- real damage cancels the warmup (the shared `TeleportMovement` damage rule;
  `teleport.cancel-on-damage` and `messages.teleport-cancelled-damage` have
  code defaults and are not in the shipped `spawn.yml`)
- cooldown
- sound feedback
- the destination chunk preloads during the warmup and the move is
  `teleportAsync` (the shared `DestinationTeleport` path described under Homes)

New players are placed directly at the configured `spawn.yml` location before their first world spawn. This is controlled by `first-join-spawn.enabled` and does not apply a warmup, cooldown, sound, or chat message. Returning players keep their logout location.

The vanilla End exit sends non-player entities to world spawn. To give mobs,
items and vehicles a separate landing area, stand at a safe Overworld location
and run `/spawn entityexit set` with `shotzokspawn.set`. This saves/enables the
protected `spawn.yml` `end-entity-exit` section without changing `/spawn`, world
spawn or player respawn points. `/spawn entityexit disable` restores vanilla
routing. The block is optional and disabled until a destination is explicitly
chosen; older files use code defaults and are not assigned invented coordinates.
The existing config writer backs up and verifies the changed section.

Routing changes only the native non-player ENDER portal event originating in an
End world. The server retains the original entity, inventory and passengers;
there is no removal/recreation or second manual teleport. Players and vehicles
carrying players keep vanilla behaviour. Nether portals, End gateways, entering
the End and cancelled crossings are untouched; event-world isolation remains
authoritative. An enabled destination must be loaded, Overworld, inside its
height limits and border and outside event worlds; otherwise the entity stays
in the End, never falling back to public spawn. Staff must choose an area with
room for the entities they intend to transport. `/spawn reload` validates the
whole location and retains the previous config if it is malformed.

Important permissions:

- `shotzokspawn.use`
- `shotzokspawn.set`
- `shotzokspawn.teleport.instant`
- `shotzokspawn.cooldown.bypass`
- `shotzokspawn.cooldown.fast`

## TPA

TPA can charge ExcellentEconomy Keys. The cost is `economy.request-cost` in `tpa.yml`: the shipped file sets it to `0` (free), and a file without the key falls back to `50` Keys. When a cost applies, the requester pays only after the destination player accepts and the warmup completes. The receiver never pays. A failed teleport refunds a charge.

Request flow:

1. `/tpa` with no player opens a dialog composer with a player-name field and a direction toggle.
2. The direction switches between "Teleport me to player" and "Teleport player to me."
3. Unsupported clients receive a paginated chest composer.
4. If outgoing confirmation is enabled, the requester confirms the target and potential key charge.
5. When the receiver's `TPA Chat Messages` setting is enabled, they get clickable Accept/Deny chat buttons because actionbar text cannot be clicked.
6. Accept opens the incoming confirmation when enabled or when safety forces it.
7. Acceptance starts the configured five-second warmup. Its countdown uses the
   actionbar; moving at least one full block from the moving player's warmup
   start, real damage (the shared `TeleportMovement` rule: uncancelled, final
   damage above zero, observed at `MONITOR`) or either player going offline
   cancels it.
8. When the warmup completes, the plugin charges the requester immediately
   before teleporting the correct player. Routine actionbar feedback remains
   visible when `TPA Chat Messages` is disabled.

Multiple incoming requests are supported. `/tpaccept` or `/tpdeny` without a player always selects the most recently received active request. Supplying a player name still selects that specific request.

A player the requester cannot see - a vanished staff member - is treated exactly
like an offline one (`TpaVisibility`): `/tpa` and `/tpahere` answer
`player-not-found`, tab completion and the chest composer omit them, and a
request whose target vanished before it was accepted (manually or through
auto-accept) lapses with `no-request` for the target and `target-offline` for
the requester instead of teleporting anyone.

Accepting a request immediately shows `messages.accepted-target` to the accepting
player, before the warmup starts. The shipped action-bar text is `Teleport
request accepted`; the reviewed migration replaces only the formerly shipped
empty value and preserves any owner-written text. It runs once: it records
`config-migrations.accepted-target-feedback: 1` in the live `tpa.yml` (a key the
shipped file does not carry), and after that an empty text is the owner's
"send nothing" and is left alone on every load and reload.

Safety checks classify the actual destination. Lava, water, dangerous blocks, blocked headroom, no floor, a void, floating air, and cramped 1x1 spaces are unsafe. The warning is shown in the Accept button lore. Unsafe destinations force a confirmation menu even when the player disabled normal confirmations, and auto-accept falls back to a normal request instead of teleporting automatically.

When the warmup completes, visibility is checked again before anything else:
if the requester can no longer see the target (the target vanished during the
countdown), the teleport is cancelled with `target-offline` for the requester
and `teleport-failed` for the target. The check runs before Keys are charged,
so there is never anything to refund.

Warmup records the accepted destination and safety assessment. Immediately before
charging Keys, TPA assesses the exact location it will use again. A newly unsafe
destination, changed unsafe reason, or unsafe destination in another block/world
cancels the teleport with the configured `teleport-failed` feedback and no charge.
The requester can send a fresh request to obtain a new confirmation. A knowingly
accepted unsafe destination in the same block remains allowed, and safe movement
of the destination player remains allowed. Disabling safety retains its existing
owner-configured meaning.

Request cooldowns remain on the UUID across reconnects until natural expiry;
pending requests and warmups are still cancelled on quit. TPA chest menus reject
drags touching their top inventory, while bottom-only drags remain ordinary
inventory actions. Dialog name fields use `PlayerNames.MAX_LENGTH` so a full
16-character Bedrock name plus its prefix fits.

Player settings independently control:

- automatic acceptance of safe requests
- all TPA-related messages
- outgoing confirmation
- incoming confirmation
- receiving `/tpa`
- receiving `/tpahere`

`TPA Chat Messages` defaults to ON. Turning it OFF suppresses TPA chat output, including incoming Accept/Deny buttons, while routine actionbar feedback remains visible. Receiving `/tpa` and `/tpahere` remains controlled independently.

Warmup duration and movement/damage cancellation are configured under
`teleport` in `tpa.yml`; the shipped duration is five seconds. Cooldown
defaults to 30 seconds. `shotzokcore.tpa.cooldown.short` uses the configured
shorter rule (5 seconds in the shipped `tpa.yml`), and
`shotzokcore.tpa.cooldown.bypass` removes the cooldown.

Core permissions:

- `shotzokcore.tpa.use`
- `shotzokcore.tpahere.use`
- `shotzokcore.tpa.accept`
- `shotzokcore.tpa.cooldown.short`
- `shotzokcore.tpa.cooldown.bypass`
- `shotzokcore.tpa.reload`

## Random Teleport And RTP Portals

Ordinary players use:

```text
/rtp
```

`/rtp` accepts no arguments and requires `shotzokcore.rtp.use` by default.
The command is enabled by default. Its target world, center, square size, Y
bounds, warmup, cooldown, permission, damage cancellation, messages,
ACTION_BAR/CHAT/DISABLED delivery and sounds are owner-controlled under
`command` in `rtp-portals.yml`. The shipped command uses the same 10,000-block
target square and 10-second ranked cooldown as the portal defaults, but has a
5-second warmup and damage cancellation (portals default to no warmup). There
is no Money or Keys cost.

Non-ranked players have a **60-second cooldown** for both commands and portals. `rank-benefits.permission` defaults to `shotzokcore.keyshop.minute-key`; players with that existing rank perk keep their target's configured cooldown (10 seconds by default), capped at the non-rank cooldown so the perk can never be worse. `rank-benefits.non-rank-cooldown-seconds` defaults to 60. Both paths resolve the same policy before submitting to the coordinator. Existing persisted cooldown deadlines are honored, and failed/cancelled requests do not create a new cooldown. Missing settings in older owner files use code defaults.

The command and every portal submit to one main-thread-owned request
coordinator. A player can therefore have only one warmup/search/settlement at
a time, and alternating `/rtp` with a portal cannot bypass the single shared
UUID cooldown. Warmup uses the shared one-block movement radius. Portal requests
still require the player to remain inside their configured portal region.
Destination search and asynchronous preloading start immediately and overlap
the countdown. A prepared destination waits for the countdown to finish; warmup
movement/damage cancellation still applies while those chunks are held. Only
after both gates finish is the cooldown prepared and the player moved. Thus
ordinary loads no longer add their entire duration after the countdown. If
loading takes longer, the same request continues with its configured searching
feedback; the timeout still expires the configured number of seconds after
warmup. Instant-permission and zero-warmup requests start loading immediately.
The final move uses the player's current look direction.
Command requests also
cancel on uncancelled damage by default; `defaults.cancel-on-damage` remains
false for existing portals unless the owner enables it globally or per portal.
Quit, kick, death, external teleport, world change, reload and plugin disable
invalidate the session token, so late chunk completions cannot teleport a new
session.

Cooldowns live in the dedicated database:

```text
plugins/ShotzokCore/data/rtp/cooldowns.db
```

It is a STRICT, WAL-mode SQLite store on a bounded single-thread executor.
Database work never blocks the Paper main thread. The cooldown is prepared
durably only after a safe destination is found and before teleporting, then
committed after Paper confirms teleport success. A normal failed/cancelled
request aborts that preparation and consumes no cooldown. If the server dies
in the narrow post-prepare ambiguity window, PREPARED remains an effective
cooldown until expiry rather than risking a duplicate teleport. A thrown
exception from the actual player move is also an ambiguous outcome and retains
PREPARED until expiry; a normal
`false` teleport result aborts the preparation. Expired rows
are cleaned in bounded periodic work. Integrity, schema or WAL failure disables
RTP only and leaves Money, Sell, Challenges and Auction services untouched.

Safe-location work uses bounded attempts, a timeout, a configurable global
request limit and a separate infrastructure ceiling of four outstanding chunk
loads (or the request limit, if lower). Requests waiting for a load slot retain
their timeout; cancelled loads still count until their callbacks complete.
Coordinates are selected uniformly and overflow-safely inside the
immutable captured target square after excluding the optional circular
`minimum-distance-from-center`. The shipped command and portal profiles both
include the center of their 10,000-block square (exclusion zero). Existing owner
configs keep their chosen value: set `command.minimum-distance-from-center: 0`
explicitly when updating an installation that used the previous 4,000 default.
No config-version bump or automatic owner-value rewrite is needed.

`engine.generate-chunks` (code default `true`; deliberately not in the shipped
`rtp-portals.yml`, so no config-version bump) controls whether the search may
generate terrain. With `true` every candidate is probed with
`getChunkAtAsync(x, z, true)`, which generates a chunk for every failed
attempt in unexplored terrain. On a world pregenerated past the target square
(for example with Chunky; the original world was pregenerated to about 13,000
blocks) set it to `false`: candidates and destination neighbours are then probed with generation
disabled, and a chunk that was never generated completes as `null` and counts
as a failed attempt instead of being generated. A non-boolean value fails the
load or reload closed, like every other engine value. If the pregenerated area
is smaller than the target square, `false` wastes attempts on the ungenerated
part and more requests end in `failed`.

The world border is checked before requesting a candidate chunk. Candidate
evaluation runs on the server thread, begins at the `WORLD_SURFACE` heightmap
(including leaves and fluids), and checks at most 32 heights per request per
tick. Failed candidates always yield before retrying. Configured/world Y bounds,
solid non-dangerous ground, two passable non-liquid blocks and the leaves policy
remain authoritative; the heightmap only skips air above the terrain.

After finding a safe spot, the direct 3x3 chunk area is loaded asynchronously,
one chunk per request at a time, yielding between loads. Shared plugin tickets
retain these chunks across cooldown preparation. Immediately before moving,
RTP rechecks eligibility, loaded chunks, border and the chosen ground/feet/head.
The final player move remains synchronous into that prepared area: this allows
the session guard to run immediately before the move, without an uncancellable
`teleportAsync` continuation moving a player after cancellation. It does not
preload the full view distance or change Paper's per-player chunk-send settings.
All success, failure, cancellation and disable paths release the request's
ticket ownership; ShotzokCore never force-unloads chunks.

Portal administration remains:

Command:

```text
/rtpportal create <id> <target-world> [size]
```

`/rtpportals` is an alias for `/rtpportal`.

Example:

```text
/rtpportal create overworld world 200
```

Setup flow:

1. Build the portal frame.
2. Select the portal trigger area with WorldEdit or FastAsyncWorldEdit.
3. Run `/rtpportal create overworld world 200`.
4. Players walking into that saved cuboid use the same secure request engine as `/rtp`.

When `size` is omitted, the portal uses `defaults.target-size` from `rtp-portals.yml` (`10000` in the shipped file; `200` if that key is missing). The size is the full width of a square centered on the configured center: with `200` and the default `0,0` center, the generated block coordinates run from `-100` through `99` on X and Z.

WorldEdit/FastAsyncWorldEdit is only required when creating portals. Runtime portal detection uses saved coordinates from `rtp-portals.yml`.

Important permissions:

- `shotzokcore.rtp.use`
- `shotzokcore.rtpportal.use`
- `shotzokcore.rtpportal.admin`
- `shotzokcore.rtpportal.instant`
- `shotzokcore.rtpportal.cooldown.bypass`

The instant and cooldown-bypass permissions apply to both entry methods.
`/rtpportal reload` cancels current requests and replaces only future immutable
snapshots. Phase 6 config migration adds the new command/engine/store defaults
once, inherits the existing owner target-size/warmup/cooldown defaults, backs
up the file, and never recreates or overwrites portal definitions. Once config
version 2 is present, owner-removed sections are not silently restored; unsafe
or malformed values fail closed with an actionable console error.

### Initial underground anti-ESP

`rtp-portals.yml -> anti-esp` owns world visibility separately from RTP's `enabled` flag. Anti-ESP reads the file itself: an RTP validation failure never switches it off, and a malformed `anti-esp` block never rejects the RTP configuration. It reloads with `/rtpportal reload`; missing leaves use code defaults. **A file without `anti-esp.enabled` keeps anti-ESP off**, so an existing owner file must opt in; the shipped template sets `enabled: true` for new installs. PacketEvents 2.13 must be installed for terrain masking. Without it, the plugin logs the missing protection and retains entity hiding and the view cap.

By default, remote 16×16×16 sections **below Y=0** are replaced by solid deepslate in the outgoing chunk packet. Sections within 32 blocks of the player's position are revealed; distance is measured to the section bounding box in three dimensions, so standing high above a base does not reveal it. The section boundary means some blocks farther than exactly 32 blocks can become visible together with a nearby section. Block entities/NBT, block changes, section changes, block actions, break animations, heightmaps and lighting follow the same concealment policy. No server blocks or inventories are changed. Moving closer or away queues a **fresh server chunk**, with current blocks, light and tile NBT; no real terrain payload is cached/replayed. Refreshes use Paper's public loaded-chunk API, deduplicated across viewers, with a default budget of four chunks per server tick.

Players and other tracked entities below Y=0 are hidden beyond `reveal-distance-blocks` (32). Paper's track event prevents spawn delivery. Non-player entities already tracked use plugin-scoped `hideEntity`. Players are **never left Bukkit-hidden**, because that would unlist them from TAB and make `canSee` false for `/tpa`, `/pay` and the mod panel: an already-tracked player is untracked with a hide-then-show, and the tracker's re-offer is cancelled while the player stays concealed. Reveals repeat the hide-then-show so the tracker spawns them again (checked every five ticks); each transition can blink the TAB entry once. A target that a viewer cannot see for another reason (Vanish, another plugin) is skipped, so anti-ESP never reveals a vanished player and never blinds staff who may see one; private entities whose default visibility is disabled are never revealed by anti-ESP. Below Y=15, the player's **send view distance** is capped at four chunks, respecting a smaller existing value. The previous value is restored above the threshold, after world change, on bypass, disable or module shutdown; an intervening change by another plugin is preserved. Simulation distance is untouched.

`shotzokcore.antiesp.bypass` is denied by default, including operators. Owners can change `bypass-permission`, exclude worlds, change the reveal range (16-96 blocks), or disable the feature. `maximum-view-distance-chunks` accepts 2-4; malformed settings are logged and the prior anti-ESP configuration stays active (disabled if it never loaded). Chunk reconciliation runs on the five-tick pass, not on every block moved, and is skipped while the viewer stays in the same block. Per-move updates reuse the last permission/world decision. Bypass, excluded and disabled views, and worlds without blocks below Y=0 (Nether, End), never decode a packet or walk tracked entities; when such a view becomes protected, the chunks in view are queued for a fresh resend because they were never recorded. A fresh chunk is resent to every player tracking it, not only the viewer whose mask changed; Paper has no per-player chunk resend.

This is a first distance-based implementation, not wall occlusion or complete protection against every ESP signal. Nearby underground entities can still be seen through walls, information already revealed cannot be erased from a modified client's cache, and sound/particle cues are not suppressed. Fresh chunk refreshes currently reach all normal watchers of that chunk; the budget limits server work, but busy servers need measurement and tuning. Real Java client packet probes cover conceal/reveal and event lifecycle; Bedrock/Geyser translation and the visual feel require a separate in-game check.

## Regional Double Jump

Double jump uses the normal Minecraft double-tap-space flight input, but only in saved cuboid regions and only in Survival or Adventure mode. The second jump launches the player in their horizontal look direction and resets only the current fall-distance counter. Leaving the region, changing to an ineligible game mode, reloading the module, quitting, or disabling the plugin removes only flight permission granted by this module. Respawning re-evaluates the grant one tick later, so a respawn inside or outside a region behaves like walking there.

The grant is tracked only in memory by this module, which is why another module must never snapshot and later restore it: a restored `allowFlight=true` is untracked and would never be revoked. Event participant snapshots and spectator sessions therefore ask `ShotzokCorePlugin.doubleJumpGrantedFlight` at capture time and record Double Jump flight as no flight. Flight from any other source (for example `/fly`) is captured and restored unchanged.

Setup:

1. Select the complete area with WorldEdit or FastAsyncWorldEdit.
2. Run `/doublejump create <id>`.
3. Edit `double-jump.yml` when the base or ranked strength needs tuning.
4. Run `/doublejump reload`.

WorldEdit is only needed while creating a region. Runtime checks use the saved world and cuboid coordinates. Multiple regions are supported.

The highest-priority matching entry under `tiers` wins. The bundled `default` tier has no tier permission, while the stronger `rank` tier uses `shotzokcore.doublejump.rank`. More ranks can be added with their own permission, priority, `forward-strength`, and `upward-strength`.

Permissions:

- `shotzokcore.doublejump.use` - use the base jump; granted by default
- `shotzokcore.doublejump.rank` - use the bundled stronger rank tier
- `shotzokcore.doublejump.admin` - create/delete/list regions and reload the config

## AFK Rewards

Every online account has its own reward countdown and receives Keys directly
in its own ExcellentEconomy balance. Accounts sharing an IP, including former
master/alt accounts, are independent. There is no `/alt`, `/alts`, link menu,
master payout, IP verification, group limit, or unlink/relink cooldown.

Default rewards are 1 Key per 60 seconds inside an AFK area for any account,
or 1 Key per 60 seconds outside an AFK area with
`shotzokcore.keyshop.minute-key`. An account inside an area gets the area reward
once, including ranked accounts; passive rewards are not stacked on top.
Leaving eligibility or disconnecting resets that account's countdown. A new
account starts its own full interval, independently of everyone else's timer.
Only one payout may be in flight per account. AFK countdowns are shown in areas;
outside-area payout notifications obey the account's personal notification setting.
The Keyshop standalone minute timer is suppressed while this engine is active.
PvP retains its per-killer/victim anti-farming rules but no longer queries groups.

`afk-rewards.yml` owns areas, reward rates, rank permissions, messages and timing.
`/afkarea reload` validates and reloads areas and rewards together, resetting
countdowns. Invalid candidates retain the previous configuration. Payouts use
the one Keys currency, `keyshop.yml` `currency` (`ShotzokCorePlugin.keyCurrency()`);
while Keyshop is not loaded that id is blank, the deposit fails and the payout
is retried.

On first startup, if `afk-rewards.yml` is absent and `alt-manager.yml` exists,
the plugin imports only enabled state, rewards, areas and applicable messages
into the new file. Custom values and deleted sections are preserved. Existing
`afk-rewards.yml` always wins; deleted areas are never reimported or restored.
Malformed legacy AFK settings fail closed. Legacy config, `data/alt-groups.yml`
and `data/alt-ip.key` remain untouched for backup/history and are no longer used.
No Keys balances are redistributed, reset or migrated. A full restart is required
to remove the old registered commands and activate personal rewards.

## Free Keys Campaigns

Players always use the argumentless `/freekeys` command. The currently active campaign is selected internally; campaign names are staff-only attribution labels and are never required from players.

Campaigns are created from the **Free Keys Campaigns** button in the verified `/adminpanel`. The creation wizard configures:

- a unique internal campaign name
- the ExcellentEconomy Keys reward
- immediate or scheduled start (`now`, a delay such as `2h`, or `yyyy-MM-dd HH:mm`)
- duration in minutes, hours, days, or weeks
- an optional maximum number of claims; reaching it ends the campaign immediately
- `LIFETIME` or `PER_CAMPAIGN` claim frequency
- exactly one of three eligibility modes:
  - `ALL_PLAYERS` - no join-date or playtime restriction
  - `NEW_PLAYERS` - the Bukkit first-join timestamp must be at or after the campaign start; an optional personal claim window may be disabled
  - `MAX_PLAYTIME` - total Bukkit playtime must be strictly below the configured threshold, for example `1h`

Recognized old group-related message defaults are migrated with a backup; custom text and deleted values remain unchanged.

Only one campaign can be active or scheduled at once. The admin pages show its remaining time, claim count, pending reservations, paid total, history, and a paginated list of player UUIDs, names, first-join times, playtime, claim times. Active/scheduled campaigns can be extended or stopped with confirmation.

Claim safety rules:

- A durable `PENDING` reservation is written before ExcellentEconomy receives the deposit request.
- A successful payment transitions that reservation to `COMPLETED`.
- A recovered `PENDING` reservation remains blocked after a crash so the same reward is never deposited twice; staff can identify it in campaign details for manual review.
- A rejected economy deposit rolls its reservation back, allowing a safe retry.
- A configured eligibility-bypass permission bypasses only the join/playtime filter, never duplicate, storage, claim-limit, or active-campaign checks.
- Each player UUID is its own claim identity. Historical group metadata stays in the audit records but does not block another account. Existing COMPLETED and unresolved PENDING claims still block their actual claimant; the normal frequency and campaign limits remain enforced.
- A `LIFETIME` claim remains lifetime-blocking even if a future campaign is configured as `PER_CAMPAIGN`.

Campaign/claim state is stored through `AtomicConfigWriter` (unique temp file fsynced before an atomic replacement where supported), retried as a whole with bounded delays for transient Windows rename locks, so a `PENDING` reservation is on disk before the deposit request is sent. Player-facing text and menu layout live in `free-keys.yml`.

`data/free-keys.yml` is parsed strictly. If it exists but cannot be parsed, or
any campaign or claim entry in it is invalid, Free Keys fails closed for that
uptime: a verified copy is written to `data/backups/`, nothing is loaded, every
save is refused so the original (and its `LIFETIME` claim history) is never
overwritten, and a claim or campaign change answers `storage-error` because its
reservation cannot be written - nothing is ever paid. A SEVERE log says to
repair the file and restart. Before this, a parse error loaded as empty and an
invalid entry was dropped, and the next save erased them.

Claims pay in the one Keys currency, `keyshop.yml` `currency`
(`ShotzokCorePlugin.keyCurrency()`), and new campaigns record that id.
`campaign.currency` in `free-keys.yml` and the id stored on older campaigns are
kept but ignored; a `campaign.currency` naming a different currency is logged
once at startup.

Optional labels with code defaults (not in the shipped file):
`labels.value.unlimited` ("Unlimited", a claim limit of 0),
`labels.value.immediately` ("Immediately", a draft that starts now),
`labels.value.not-set` ("&cNot set", a draft without an internal name) and
`labels.value.unknown` ("Unknown", a claim with no recorded first join).

### Creating AFK areas

1. Make a complete cuboid selection with WorldEdit or FAWE.
2. Run `/afkarea create <name>`.
3. Confirm it with `/afkarea list`.
4. Use `/afkarea delete <name>` to remove it.

Area names accept 1-32 lowercase letters, numbers, underscores, and dashes after normalization. Runtime detection uses the saved cuboids in `afk-rewards.yml`; WorldEdit is not needed for each reward tick.

Permissions:

- `shotzokcore.afkarea.admin`

## Staff Vanish

`/vanish` opens a configurable menu with one vanish switch and one reconnect switch. `/vanish on`, `/vanish off`, and `/vanish toggle` provide direct control. With reconnect enabled, state is stored by UUID in `data/vanish.yml`, so a vanished staff member remains vanished after reconnecting or restarting the server. With reconnect disabled, vanish ends when the player leaves. `/vanish reload` reloads the owner-facing `vanish.yml`.

While vanished:

- every player hides the vanished player through ShotzokCore's plugin-scoped visibility state
- OPs and currently vanished staff see a floating skin head for other vanished players; the actual player entity stays hidden
- join and quit messages are always suppressed; there is no per-player setting or vanish imitation broadcast
- the player is removed from command player-name suggestions, including ShotzokCore and global Paper tab-completion events
- block breaking and placement are blocked, unless the Build ability is on; so are bucket emptying and filling, placing and breaking paintings/item frames (an arrow counts as its shooter), igniting blocks, and priming TNT
- attacks against players, mobs, and other damageable entities are blocked, unless the Hit entities ability is on. "Attack" uses the shared `PlayerAttackers` rule that Bounties also uses: direct hits, projectiles and thrown potions by their shooter, primed TNT by its igniter, lingering clouds by their source, and tamed pets by their owner
- splash and lingering potions thrown without Hit entities affect nobody but the thrower, including non-damaging effects (slowness, blindness, levitation) that never reach the damage event
- item dropping and pickup are blocked, unless the Items ability is on; so are armor-stand item swaps, placing, rotating or removing an item-frame item (including punching it out), taking or inserting a lectern book (the book stays readable), flower pots, and the right-click item slots of chiseled bookshelves, decorated pots, jukeboxes and shelves
- collisions are disabled
- block containers and Ender Chests open as detached read-only snapshots, avoiding live inventory mutation and chest open effects; the off-hand interaction is cancelled too, so it cannot open the live container
- doors, trapdoors, levers, buttons and other redstone inputs are deliberately left usable, because staff need them to move around; they still make their normal sounds and redstone output, so using them can give a vanished player away
- configured hostile mob spawns near the vanished player are suppressed through the existing per-player Mob Spawning policy
- mobs cannot target the vanished player
- physical interactions (pressure plates, tripwire, farmland, turtle eggs) are blocked
- death and advancement messages are cleared at `HIGH` priority, before Settings' `HIGHEST` rebroadcast, so no player receives them
- the death message of a player **killed by** a vanished player (Hit entities on) is cleared the same way, so "Victim was slain by StaffName" is never shown. The killer is vanilla's credited killer or the player behind the fatal damage by the shared attacker rule. Suppressing, rather than rewriting the name, is deliberate: any message would still reveal that someone invisible did it. Bounties never settle such a kill either (see Bounties, Payout attribution)
- the standard `vanished` player metadata is set (and cleared on unvanish or quit), which TAB and other plugins read

### Staff head visibility

With `staff-heads.enabled: true` (also the fallback for older configs), OPs and
players currently in vanish with `shotzokcore.vanish.use` see a floating player
head at each other vanished player's head position. Having the vanish permission
alone does not grant this view. Ordinary players receive neither the real player
nor their head. A vanished player never sees their own head. Both players keep their real
gamemode, inventory and abilities; this does not grant spectator flight or noclip.

The head is a private, nonpersistent ItemDisplay using the online player's skin.
It is invisible by default **before spawning**, then shown only to authorized
viewers in the same world. Tracking also checks the same authorization rule.
It follows position and look direction each tick, including crouching. Permission
and OP changes are reflected on the next tick, and the head is removed when
vanish ends, its owner quits/dies, the feature is disabled or the plugin shuts
down. World changes replace the head without loading extra chunks. A visual
failure removes the displays and keeps real players hidden. `/vanish reload`
applies the optional flag; setting it false restores fully hidden staff.

This is a skull display, not a client-side spectator gamemode change. Java/Bedrock
skin rendering and smoothness still require an in-game check (Bedrock depends on
Geyser's display/skull support). Tab, suggestions, broadcasts, containers and
the Combat/Build/Items gates keep their existing rules.

`data/vanish.yml` is only written after it has been read successfully. Paper
calls the module's disable even when core startup failed before vanish loaded,
and an unguarded save would then replace every persisted vanish, reconnect
choice and ability toggle with an empty file. A file that exists but cannot be
parsed is left untouched and logged as severe; vanish changes are not saved
until it is repaired or removed and the server restarts. Saves are atomic
(temporary file, then move).

When a player who is not vanished joins, every online player is told to show
them again. Vanish can end while its owner is offline (quitting with reconnect
disabled, or a player-data reset), and without this the rejoining player could
stay hidden from players who never left.

Persisted vanish never outlives the permission. When a vanished player without
`shotzokcore.vanish.use` joins, runs `/vanish` or clicks the vanish menu (and on
module enable), their vanish is removed, saved and logged as a warning. Without
this a demoted staff member would rejoin invisible with no way to turn it off.

### Vanish abilities

Staff can switch three blocked actions back on for themselves while vanished.
Each has its own permission on top of `shotzokcore.vanish.use`, and its toggle
only appears in the `/vanish` menu for staff who hold that permission:

| Ability | Allows while vanished | Permission | Command | Default slot |
| --- | --- | --- | --- | --- |
| Hit entities | attacking mobs and players directly, with projectiles, TNT, potions or pets | `shotzokcore.vanish.ability.combat` | `/vanish combat [on|off|toggle]` | 12 |
| Build | breaking and placing blocks, buckets, paintings/item frames, igniting, priming TNT | `shotzokcore.vanish.ability.build` | `/vanish build [on|off|toggle]` | 13 |
| Items | picking up and dropping items, armor stands, item frames, lectern books, flower pots, bookshelf/pot/jukebox/shelf slots | `shotzokcore.vanish.ability.items` | `/vanish items [on|off|toggle]` | 14 |

Every ability starts off, so vanish behaves exactly as before until a staff
member switches one on. Toggles are per player, stored by UUID under
`abilities` in `data/vanish.yml`, survive restarts, and are cleared by a player
data reset. An ability applies only while its toggle is on *and* the player
still holds its permission, so removing the permission blocks the action again
immediately without touching the saved toggle.

The toggles need no new keys in `vanish.yml`; they use code defaults. Because
`menu` and `messages` are owner-managed, an owner who wants different wording
or icons adds them to their live file: `menu.combat-toggle`,
`menu.build-toggle` and `menu.items-toggle` (same shape as `menu.vanish-toggle`:
`slot` (`-1` hides that toggle; this also works for `menu.vanish-toggle` and
`menu.reconnect-toggle`), `enabled-material`, `disabled-material`, `name`, `lore`, with
`%status%` and `%ability%`), `menu.ability-labels.combat|build|items`, and the
messages `ability-enabled` / `ability-disabled` (`%ability%`). Validation
checks these paths when present.

Item pickup is also switched off at the source (`setCanPickupItems`) while
Items is not allowed. That flag is re-derived on every `/vanish` command, on
each pickup attempt, on join and on every toggle, so a newly granted or revoked
Items permission applies from the next of those.

Blocked-action feedback uses these `messages` keys, each with a code default so
no key is needed in `vanish.yml` (the shipped file does not carry the first
three; before this the raw key name was shown):

| Key | Code default | Used for |
| --- | --- | --- |
| `break-blocked` | `&cYou cannot break blocks while vanished.` | block break, bucket fill, painting/frame break |
| `place-blocked` | `&cYou cannot place blocks while vanished.` | block place, bucket empty, painting/frame place, ignite, TNT |
| `items-blocked` | `&cYou cannot move items while vanished.` | armor stands, item frames, lecterns, flower pots, bookshelf/pot/jukebox/shelf |
| `combat-blocked`, `drop-blocked`, `pickup-blocked`, `container-read-only` | the shipped text | unchanged |

The menu, action-bar feedback, combat message, mob-spawn override, cooldown, detached-container title, and sounds are configurable in `vanish.yml`. Grant `shotzokcore.vanish.use` only to trusted staff. The reload permission is `shotzokcore.vanish.reload`.

## Event Builder And Pre-Game Lobby

`/event admin create` opens the staff-facing builder, while `/event admin saved` and `/event admin kits` manage reusable data. Opening a saved preset and clicking Publish creates its temporary world, preloads the configured spawn chunks, and only then broadcasts the clickable `/event` join command.

An event preset stores:

- event name and random or fixed seed
- a thick flat world theme such as Plains, Desert, or Snow
- starting/minimum border radius plus shrink delay, amount, and interval
- minimum/maximum players, maximum winners, and join duration
- disconnect policy, reconnect grace duration, and toggles for pearls, block breaking, and block placement
- one reusable event kit
- winner console commands supporting `%player%` and `%place%`

The kit editor captures the editing admin's current storage inventory, armor, and offhand into a virtual editor. The admin's real inventory is never replaced by the editor. Saved kits and presets use stable internal IDs, so renaming a kit does not invalidate existing presets. A kit referenced by a saved preset cannot be deleted.

Presets and kits are saved atomically under:

```text
plugins/ShotzokCore/data/events/presets.yml
plugins/ShotzokCore/data/events/kits.yml
```

`events.yml -> world-themes` defines the deep layers and biome for each selectable theme. This section is owner-managed: deleting a theme is preserved across reloads and migrations. The generator reads these definitions whenever a saved event is published.

The event system generates thick flat terrain directly through Paper's modern chunk-generation stages. The default Plains, Desert, and Snow themes have 65-block-deep terrain starting at Y `0`; they are not vanilla three-layer superflat worlds. Vanilla noise, caves, structures, decorations, mobs, weather, fire spread, and PvP are disabled in the temporary lobby world. The GUI's border value is a radius and is converted to Paper's border diameter.

During the configured join window:

- `/event` atomically saves the player's previous location and complete survival inventory before changing any items
- the selected reusable kit replaces storage, armor, and offhand, while the event Ender Chest starts empty
- maximum-player limits are enforced
- the clickable broadcast and action bar show the live countdown
- damage, hunger, death drops, block changes, item use, drops, pickups, containers, entity and armor-stand interaction, portals, projectiles, and non-event commands are blocked
- `/event leave` restores the previous location, inventory, armor, offhand, Ender Chest, and selected hotbar slot
- a participant who is still online and runs `/event` again is returned to the lobby spawn
- a participant who disconnects before `LIVE` (during `JOINING` or `READY`) is removed from the roster; their location and inventory are restored when they reconnect, and they can only rejoin through `/event` while joining is still open. Dropping below the minimum during `READY` cancels the event

When the timer ends below the minimum-player count, the event is cancelled automatically. Otherwise joining closes after pending join teleports finish and the phase becomes `READY`. This avoids racing a late join teleport against the combat spawn teleport. The same repeating event timer continues driving the combat countdown so the event always advances from `READY` to `LIVE`. Players are spread around a safe ring inside the starting border, frozen at their assigned positions, and shown the configurable combat countdown. Player damage, item use, explosions, and terrain changes remain blocked until the phase changes to `LIVE`.

During `LIVE`:

- PvP, crystal/anchor combat, item use, drops, pickups, hunger, and environmental damage are enabled
- Ender Pearls obey the preset toggle; every loaded pearl thrown by a player before joining is removed during the safe inventory swap
- manual block breaking/placement and explosion terrain damage obey the preset toggles
- the border starts shrinking after the configured delay, by the configured radius amount and interval, until the minimum radius
- border damage and its safe zone are configurable under `events.yml -> live`
- death eliminates the player and drops their **event inventory**; the separately saved survival inventory never becomes event loot
- event kills appear in each participant's action bar, including eliminated spectators; a missing `%kills%` in an older action bar appends `combat.kills-actionbar` (blank disables that label)
- melee, projectiles, player-owned TNT/clouds/pets, crystal detonations/chains and charged-anchor detonations can earn kill credit; anchor attribution uses the actual accepted anchor interaction and exact explosion source, not the vanilla “intentional game design” death text or nearest player
- recent damage credit expires after `combat.kill-credit-seconds` (60 by default); self-kills and cancelled/zero-damage hits never count. A detonation can credit its attacker even if that attacker dies first in the same explosion
- eliminated players automatically respawn as Spectators inside the arena and can leave with `/event leave`; they do not affect alive counts or receive rewards
- `/event leave` is a forfeit with the player's current placement
- `ELIMINATE` disconnect policy removes a player immediately
- `GRACE` keeps the player alive for the configured reconnect duration and returns an on-time reconnect to the saved combat position

Staff with `shotzokcore.event.spectate` can use `/event spectate` after world
preparation. Spectators are not participants, never receive an event kit, and
do not affect player counts, placements, tournament rosters, or rewards. Their
previous location, game mode, and flight state are durably written before
Spectator mode is enabled. While the session exists, outside commands (except for operators),
cross-world teleports, game-mode changes, item interaction, and combat are
blocked; in-world Spectator teleports remain available. `/event leave`, a
normal disconnect, event stop, plugin shutdown, and restart recovery all
restore the saved state before the player can return to survival worlds. An
offline spectator remains queued in `data/events/runtime.yml` until the next
join restore succeeds.

Winner selection runs one tick after eliminations so one explosion can process all of its deaths before placements are decided. The event finishes when the configured maximum number of winners remains. With multiple winners, remaining health determines `%place%`; UUID order is the stable tiebreaker. An event with no survivors ends without rewards.

Winner commands are resolved (`%player%`, `%place%`, `%event%`) when the winner is decided but are **not** run then: the winner still holds the event kit, and the restore that follows replaces the whole inventory, which would destroy any item reward. Each winner's resolved commands are queued under `pending-rewards` in `data/events/runtime.yml` and run from console only after that winner's participant restore has been verified (see below). A winner who is offline or whose restore is held receives them after the restore succeeds on reconnect; a queued reward whose restore already finished is dispatched on the next join. Delivery is **at-most-once**: the reward is removed from runtime storage (and that removal saved) before any command runs, so a crash in between loses the reward rather than paying it twice. Every queue and dispatch is logged with the reward id and the exact commands so staff can pay a lost reward manually. If runtime storage cannot be saved, the reward stays queued and nothing runs.

An eliminated participant retains the original durable survival snapshot while spectating. Inventory/Ender Chest, game mode and flight restore through the same verified return path on `/event leave`, event stop or reconnect after recovery. Spectator teleports stay inside the active event world; pickups, item interaction, combat and game-mode changes stay blocked. Holders of `shotzokcore.event.admin` can execute commands while participating or eliminated, while these inventory/world boundaries remain enforced; there is no separate operator bypass, so a LuckPerms denial of that node applies to operators too. Immediate respawn is enabled; the server also requests respawn on the next tick and retries after 10 seconds if the client remains dead. A repeated `/event admin stop` forces pending respawns immediately.

Winners enter `FINISHING` for a configurable celebration (10 seconds by default), with **VICTORY ROYALE**, winner names and damage-free gold fireworks. Winners and eliminated spectators remain in the arena until the deadline. `celebration` controls the title, subtitle, action bar, duration (0-60 seconds), and firework toggle/color. Setting the duration to 0 restores immediate cleanup. An administrator can stop the event during the celebration; rewards still wait for verified inventory restoration. An event with no winners skips the celebration.

Arena controls are available to `shotzokcore.event.admin` holders, including console, during `LIVE` only:

```text
/event admin border <radius> [seconds]
/event admin border set <radius> [seconds]
/event admin border shrink <blocks> [seconds]
/event admin floor <layers>
/event admin floor bedrock
```

Border values are **radius**, converted to diameter for Paper. Controls reject increases, non-finite values, radii below 1, and transition times outside 0-3600 seconds. The automatic shrink target/timer follows the new radius without enlarging it later. Floor removal processes only loaded arena chunks, bounded by `ground-removal.blocks-per-tick` (2048 by default); it preserves bedrock and removes theme layers down to the top bedrock layer. Themes without bedrock refuse removal. New chunks inherit the lowered generator ceiling; previously generated chunks loaded later are queued for the same edits. No command loads an arena-wide set of chunks or touches survival worlds. Ground removal takes time in larger arenas and does not remove structures above the original theme surface.

### Three-stage tournaments

Tournament Control is an orchestration layer over saved events; it does not
hardcode Crystal, Diamond SMP, Mace, kits, worlds, seeds, borders, or combat
rules. Staff selects three different saved presets in order. Each selected
preset must be valid and configured for exactly one winner. The Tournament
Builder also exposes a separate `Final: First to X` control. It defaults to 1,
accepts 1-10, uses left/right click to adjust, and shift-click to reset.

The lifecycle is:

1. Stage 1 opens normal `/event` registration. At least three players must
   reach the start, and that exact UUID roster is durably frozen.
2. The stage-1 winner advances directly to the final. Every other frozen-roster
   player is eligible for stage 2; players who were not in stage 1 are rejected.
   When staff starts stage 2, every online eligible player is joined and moved
   automatically. The stage-1 winner is deliberately excluded, and the normal
   public `/event` join broadcasts are suppressed for this round.
3. The stage-2 winner joins the stage-1 winner as the only two eligible players
   for stage 3. When staff starts the final, both online finalists are joined
   and moved automatically without public `/event` join broadcasts.
4. Stage 3 is the final. Each event winner scores one durable final point. If
   the winner has not reached the configured first-to target, both finalists
   are automatically placed into a fresh copy of the stage-3 event after the
   previous world and player state have been cleaned up. Kits and event state
   therefore reset for every point. The first finalist to reach the target is
   announced as tournament champion.

Staff starts stages 2 and 3 from Tournament Control, which allows a break
between rounds and makes a cancelled or failed stage explicitly retryable.
Final rematches start automatically while both finalists are online. If either
finalist is offline, the series pauses without changing its score and staff can
retry the final from Tournament Control when both are available.
The transition broadcast says that the completed round is finished and that
the next round will start soon; it does not expose the staff start workflow.
Retrying stage 1 after registration closed reuses the frozen roster rather than
opening late registration. The normal per-stage join window still gives offline
eligible players time to reconnect. A participant may leave or be eliminated
under the selected preset's normal rules, but the frozen roster remains the
authority for later-stage eligibility.

Stage 1, stage 2, and non-clinching final points announce their winner but
deliberately suppress the saved preset's winner console commands. Only the
final point that reaches the first-to target executes those commands, so the
tournament prize is paid exactly once. Staff cancellation uses a confirmation
screen, stops any active stage, restores participants through the normal
inventory-recovery path, and clears the tournament roster.

Once the clinching final point is recorded the champion is durable, so the
cleanup of that final always announces the champion and clears
`tournament.yml`, even when the stop reports an incomplete round because a
participant restore is held. The held restore continues on its own recovery
path (the champion's queued prize still waits for their verified restore), and
a new tournament is no longer blocked by it. A held restore before a champion
exists still pauses the stage for a staff retry.

Tournament validation and placeholder text is read from `events.yml` with the
shipped wording as code defaults: `validation-labels.winners` ("winner limit"),
`text.tournament-errors.three-events`, `.three-different-events`,
`.stage-preset`, `.stage-invalid` and `.stage-one-winner` (the last three accept
`%stage%`), plus `text.tournament-unknown-event` ("Unknown"),
`text.tournament-not-selected` ("Not selected"),
`text.tournament-missing-preset` ("Missing preset") and
`text.tournament-no-player` ("-"). These keys are not in the shipped file; add
them to override the defaults.

Tournament progress is stored atomically in:

```text
plugins/ShotzokCore/data/events/tournament.yml
```

The selected stable preset IDs, first-to target, frozen roster, finalists, and
final score survive a restart. Version-1 tournament state is read as first-to-1.
The in-progress temporary event itself still follows the existing recovery
contract: it is aborted, inventories are restored, and staff can retry the same
tournament stage afterward. Presets referenced by an active tournament cannot
be deleted.

An administrator can stop any phase from `/event admin`; online players are returned before the temporary world is unloaded and deleted. Offline returns stay queued.

If Paper refuses to unload a temporary world (usually because someone is still
inside it), everyone left is moved to the primary spawn through the same
restore-aware evacuation and the unload is retried once on the next tick. A
world that still cannot be unloaded is logged and left alone. On every startup
the event module sweeps the world container for leftover folders and deletes
them, but only a folder that matches the exact generated
`shotzok_event_<preset>_<time>_<8 hex>` name, is a real directory (never a
symbolic link), carries a world marker (`level.dat`, `uid.dat` or
`session.lock`), is not a loaded world and is not the recovered active event
world, which has its own cleanup path. No other folder is ever touched.

Nothing may carry event items out of a temporary world. Portal creation (lit or paired) is cancelled in every `shotzok_event_` world, and player portals, entity portals (items, boats, minecarts) and cross-world entity teleports such as end gateways are cancelled whenever the source or destination is an event world.

Runtime recovery is stored atomically in:

```text
plugins/ShotzokCore/data/events/runtime.yml
```

Inventory snapshots are written before the kit swap. Pending snapshots and
returns prevent a fresh join from capturing a second inventory, including the
login delay and tournament auto-enrollment. New entry also waits for any Sell,
Auction or Money Shop inventory transfer. Missing playerdata verification keeps
new inventory swaps unavailable.

Participant restoration first persists a unique `restore-ids` entry alongside
the original snapshot. The restored inventory and an `EVENT_RESTORED` receipt
are then saved to the player. The shared off-main verifier must read that exact
receipt from primary playerdata before snapshot, return and restore intent are
removed from runtime storage. Runtime files are forced before atomic replacement.
Failed playerdata verification or runtime finalization retains recovery and the
inventory guard. A matching receipt retries proof/finalization without restoring
the inventory a second time. The receipt can remain after success; each later
restore gets a new identity. Older runtime files without restore IDs remain
readable and receive an ID before restoration begins.

Join rollback, leave, reconnect, admin stop and restart use this participant
restore path. Tournament cleanup waits for its verification futures; a held
restore prevents automatic continuation as a successfully completed round.
A server restart intentionally aborts the event rather than resuming it; offline
participants restore on their next join. Storage failures require preserving
runtime and playerdata together, fixing the storage problem, and reconnecting or
restarting for recovery. Never remove a held snapshot to unlock a player.

Combat snapshots also preserve health, hunger, XP, game mode/flight, fire, and potion effects. Event participants start in Survival with full health/food and no outside effects, then receive their exact previous state during restoration. Older recovery snapshots without these newer state fields remain readable and restore their inventories without overwriting unknown state.

Permissions:

- `shotzokcore.event.use` - view or join an active event
- `shotzokcore.event.spectate` - securely spectate an active event
- `shotzokcore.event.admin` - create, edit, publish, stop, delete, and reload events and kits

## Advancement And Challenge Key Rewards

The Level/XP/Rebirth product is retired. `/level`, `/axp`, `/advancementxp`
and `/rebirth` are not registered, their menu/settings/profile/admin entry
points are removed, and the Level leaderboard is disabled. Legacy player YAML
fields and old configs are preserved as read-only migration evidence; they are
not converted into Keys and are not deleted.

Completing a newly observed advancement now pays the configured ExcellentEconomy
Keys currency directly. Advancement, challenge and legacy level Key payouts all
read that id from `keyshop.yml` `currency` (`ShotzokCorePlugin#keyCurrency`),
the only id the Keyshop deposit accepts, rather than a hard-coded `keys`. Free
Keys, AFK and PvP rewards use the same id (see their sections).

Rewards for one player are paid one at a time. An advancement completed while
that player's previous reward is still in flight (entering the Nether grants
`story/enter_the_nether` and `nether/root` in the same tick) is queued behind
it and paid next. Only a pending receipt with no chain running - one loaded
from disk after a crash - is treated as a manual hold. If a chain itself stops
on a manual hold, any advancements still queued are named in a `SECURITY` log
line for manual review instead of being dropped silently. Advancements are not
rescanned on join, so nothing already done before rewards existed is paid
retroactively. On an upgrade, `advancement-keys.yml` is generated from the
existing legacy XP reward table with `max(1, round(XP / 10))`; the default 25 XP
therefore becomes 3 Keys. A fresh install has no legacy table, so it gets the
reviewed table bundled in the JAR instead; that table is validated before it is
written, and an existing active table is never replaced. The existing `rewarded-advancements` set is reused, so already
rewarded advancements never receive a retroactive second payout.

Advancements earned inside a managed event world, or while the player still
holds an event inventory (an event kit), pay no Keys. The event-world test is
the same `DeathRewardPolicy` rule that kill rewards and bounties use. The
vanilla advancement itself cannot be withheld (Paper's advancement event is not
cancellable), so it is still granted; because advancements are never
rescanned, its Key reward is forfeited rather than paid later. Without this an
event kit's diamond armour paid "Cover Me with Diamonds" to every participant.

Challenge schema 4 similarly migrates each owner-managed `xp` value to `keys`
using the same conversion and backup-first migration. Challenge Key claims use
their own database (`data/challenges/sell-challenges-keys.db`) so a legacy
prepared XP claim can never be interpreted as a Key amount.

Both reward paths write a durable pending receipt before calling the external
Keys provider and finalize it afterward. A crash with an ambiguous external
outcome is retained as a manual hold and is never replayed automatically. This
prefers a recoverable missed payout over duplicating premium currency.

The asynchronous Keys deposit (`ShotzokCorePlugin#depositKeys(UUID, ...)`)
returns a three-valued `KeyDepositResult`: `APPLIED`; `REJECTED` when nothing
could have committed (Keyshop or currency unavailable, currency id mismatch,
non-positive amount, or ExcellentEconomy reporting an unsuccessful operation);
and `UNKNOWN` when the provider future failed or timed out, completed without an
operation, threw, or returned an unreadable result. An `UNKNOWN` outcome is never
treated as a refusal: both reward paths keep their durable pending receipt as a
manual hold and log a `SECURITY` line naming the player and amount, so a Keys
payment that may already have committed is never replayed. Only `REJECTED` rolls
the receipt back.

## Sell-Earnings Daily Challenges

Challenges are available from `/menu`, `/guide` and `/challenges`. The aliases
`/challenge`, `/challanges` and `/challange` remain supported.

Every day at the configured reset (`schedule.reset-time` in
`schedule.timezone`; the shipped `challenges.yml` uses `02:00 Europe/Brussels`),
the server selects the same five Challenges for everyone:

- 3 different farming targets
- 1 mob target
- 1 mining target

Staff with `shotzokcore.challenges.admin` can open `/challenge admin` (including the `/challange admin` typo alias). Today's active Challenges are sorted to the top. Left-click toggles whether a definition is active for the current cycle; right-click toggles whether it belongs to the future automatic recycle pool.

The current-cycle selection is restart-safe and expires automatically at the next scheduled reset, when the normal deterministic recycle and countdown continue. Pool changes are written to each definition's live `enabled` value in `challenges.yml` without changing today's selection. The editor prevents removing pool definitions below the configured `selection.farming-count`, `selection.mob-count`, or `selection.mining-count`. Today's selection cannot exceed those per-category counts; disable one current entry before enabling its replacement.

The menu title, lore, status labels, messages, filler, buttons, and sounds are configurable under `admin-menu`, `messages.admin-*`, and `sounds.admin-*` in `challenges.yml`.

Progress is personal and measured in exact integer cents earned by the seller
from trusted completed `/sell` receipt lines. One receipt can credit multiple
active definitions, but each definition receives only the subtotal of its own
configured `sell-materials`. Excess earnings are retained toward later runs;
they are not discarded at the target. Challenges award configured Keys and
never mint Money. The player clicks a ready entry to claim one run, or
uses Challenge auto-claim; another retained run may then be ready immediately.

Today's active Challenges always fill the menu's `gui.challenge-slots` first.
Retained claimable runs follow in the remaining slots: first current-cycle runs
of a definition an admin deactivated mid-cycle (still claimable, not
pinnable; extra lore from the optional `gui.inactive-lore` list), then runs
from earlier cycles, oldest first (`gui.previous-cycle-lore`). A retained run
never hides one of today's Challenges. When claimable runs do not fit (the
shipped menu has five slots for five daily Challenges), an "Unclaimed rewards"
button appears at `gui.unclaimed-slot` (default `4`; `-1` hides it) and each click claims the
oldest hidden run through the normal claim path. Its item is configurable under
`gui.unclaimed-item` (`material`, default `CHEST`; `name`; `lore`, with
`%count%`, `%challenge%`, `%keys%` and `%cycle%`); none of these keys are in the
shipped file, so the code defaults apply until the owner adds them. Auto-claim,
the pinned scoreboard line and the claim lookup always use the complete list,
never the menu's truncated display, and the pinned line only considers the
current cycle's pin.

Right-clicking a current-cycle Challenge pins it to the scoreboard. Every player can have at most one pinned Challenge: pinning another one replaces the previous pin, and right-clicking the pinned Challenge again removes it. The pin survives reconnects and completed runs during the same cycle, and the menu reopens with the same Back target it was opened with. The GUI hints, feedback, sound, enabled state, Money-formatted progress line, and claim-ready line are configurable under `gui.pin-lore`, `gui.pinned-lore`, `messages.pinned`, `messages.unpinned`, `sounds.pin`, and `pinning` in `challenges.yml`.

Grant `shotzokcore.challenges.autoclaim` to unlock the personal Challenge
auto-claim ON/OFF toggle in `/settings`; the permission does not enable it by
itself. It defaults to OFF. Its global switch, label and stable permission node
remain under `settings.challenge-auto-claim` in `settings.yml`. There is no
Quest auto-claim model or setting.

Default candidates:

| Type | Candidates |
| --- | --- |
| Farming | carrots, wheat, sugar cane, bamboo, sea pickles, sweet berries |
| Mobs | zombies, skeletons, creepers, spiders, pillagers |
| Mining | cobblestone, basalt, stone, dirt, netherrack |

Each definition independently configures:

- `enabled`, `name`, `objective` and `icon`;
- an explicit non-empty list of current item `sell-materials`;
- a strictly parsed positive `target-money` decimal;
- a positive `keys` reward.

For example:

```yaml
farming:
  sea-pickles:
    enabled: true
    name: "&fEarn %target% by selling pickles"
    objective: " "
    icon: SEA_PICKLE
    sell-materials: [SEA_PICKLE]
    target-money: "100000.00"
    keys: 20
```

`keys` is required. A legacy `xp` value is converted once by the schema 4
migration described above and the `xp` key is then removed, so a current
definition never carries both.

Targets are fixed Money amounts and never derive dynamically from `sell.yml`.
They were tuned for the original server's price sheet and are not a general
balance recommendation. Mob definitions use explicit conservative drop
mappings such as rotten flesh, bone/arrow, gunpowder, string/spider eye and
crossbow/arrow. Review the price sheet and every target/drop mapping together
before opening a server: changing one without the other changes Challenge
difficulty.

The shared GUI supports `%progress%`, `%target%`, `%remaining%`, `%percent%`,
`%keys%`, `%material%`, `%objective%`, `%status%`, `%completions%` and
`%reset%` where relevant. `%xp%` remains accepted as a legacy alias of
`%keys%` and resolves to the same reward value. Exact settlement/progress
formatting is used for Challenge amounts. The `%reset%` countdown text is
`gui.reset-format` (default `%hours%h %minutes%m`, today's shipped wording; the
key is not in the shipped file).

### Challenge SQLite, recovery and legacy archive

Active Phase 3 Challenge state lives only in:

```text
plugins/ShotzokCore/data/challenges/sell-challenges-keys.db
```

This is an isolated schema-v1 SQLite database with application ID
`0x53434833`, mandatory WAL, foreign keys, full synchronous writes, trusted
schema disabled, a busy timeout, a process lock, a bounded serialized executor
and exact schema/history validation. Its 17 `STRICT` tables cover migration
history, source stream state, immutable cycles/definitions/materials,
append-only selection events, player progress, receipt decisions/lines/
credits, Key award heads/claims/attempts (the tables keep their historical
`challenge_xp_*` names), durable cross-store player-reset
intents, and immutable completed-reset plus per-definition reset audit rows.

Startup runs SQLite integrity/foreign-key checks, exact schema-object SQL
comparison, snapshot/hash validation, contiguous cursor/decision checks,
receipt decision reconstruction, progress-versus-receipt/reset reconciliation,
claim count checks and per-player award-chain reconstruction. Ambiguous state
blocks only the Challenge mutation path; Money and already completed Sell
transactions remain available. There is no automatic guess/rewrite recovery.
Preserve the database, WAL/SHM companions and logs before intervention.

The receipt worker uses bounded pages and owner-configurable idle/retry delays;
it never blocks Paper's main thread. Bukkit/player/menu/Adventure work returns
to the main thread. Accepted database operations drain during normal shutdown,
new work is rejected once closing begins, every abandoned future is completed
exceptionally on a forced shutdown, and the JDBC connection closes before the
process lock is released.

Cycle creation and its initial deterministic selection commit in one SQLite
transaction from one captured configuration fingerprint. A fault between those
inserts rolls both back. Timezone/reset-time changes are rejected by live
reload and by the future-pool editor; changing that identity requires a
reviewed stopped-server migration. A receipt from an entirely missed historic
cycle is recorded as a permanent no-op so it cannot wedge later receipts or
become eligible retroactively. That no-op never applies to the cycle that is
current now: the consumer checks the cycle once per poll, so before consuming a
receipt completed in the current scheduled cycle that is not installed yet (a
sale just after the daily reset), it installs that cycle first. Cumulative-
progress exhaustion quarantines only that receipt and advances the cursor;
reset-audit aggregate overflow rejects only that reset while the Challenge
store stays available.

The source stream keeps a durable cursor and a high watermark. The watermark
is fed only by heads the consumer itself read from Money, always with
`MAX()`. A consume fails the stream only when its head is below the durable
cursor or below the event it offers; the consumer reuses one head for a whole
page, so a head older than the watermark is normal. `bindSource` rejects a
head below the watermark or cursor, and the first bind after the store opens
(startup, before any reset can race it) also rejects a head below any reset
cutoff, so a Money database restored behind history still fails closed.
Earlier builds raised the shared watermark from `preparePlayerReset`, which let
a reset between two consumes of one page fail the stream durably with
`SOURCE_HIGH_WATERMARK_REGRESSION`. On startup a stream failed with exactly
that code is re-armed to `READY`, with a warning, when the same source and
activation cutoff are presented with a Money head at or above both the cursor
and the stored watermark. Every other failure code stays `FAILED`.

Key claiming is a recoverable cross-store saga. Challenge SQLite first writes a
`PREPARED` claim with the frozen base/adjusted Key amount, deterministic
claimed run, per-player award sequence and hash-chain proof. The award leg
(`AdvancementXpPlugin.applyChallengeAward`, main thread) checks the chain,
durably stages a `PENDING` Key award proof in the player's data file, deposits
the Keys through ExcellentEconomy, then durably finalizes an `APPLIED` proof
with the operation UUID and receipt hash. A refused (`REJECTED`) deposit rolls
the proof back; a deposit whose outcome is `UNKNOWN` (provider timeout, error
after commit, unreadable result) or whose final save is uncertain leaves the
`PENDING` proof as a manual hold that is never replayed automatically, preferring a
recoverable missed payout over duplicate premium currency. Refused deposits are
retried by claim recovery at most three times per claim per server run (each
attempt costs two fsynced player-data saves); the third refusal logs one
`WARNING` naming the claim, player and amount, returns `REJECTED`, tells an
online player `claim-failed`, and stops automatic retries. The claim stays
`PREPARED` with nothing paid, so fixing Keyshop/ExcellentEconomy or the
`keyshop.yml` currency and restarting retries it. An exact replay of
an `APPLIED` award re-saves and returns `ALREADY_APPLIED` without depositing
again. Only that durable proof lets Challenge SQLite acknowledge the claim and
increment one claimed run. Manual/auto-claim races, restart and
acknowledgement loss therefore cannot award twice.

Before a player may start a new claim, the latest acknowledged SQLite award is
compared with the Key award proof in that player's data file. An initial player
must have the initial zero proof; an experienced player must match sequence,
chain hash, operation UUID and receipt hash exactly on an `APPLIED` proof. A
valid but older restored file is not guessed forward: only that player's
Challenge claim path is blocked with an actionable security diagnostic.
Pending claims still replay their same operation safely. The proof is dropped
while an award is being applied and re-verified after its acknowledgement;
auto-claim runs only against a verified proof (it is re-triggered when the
proof verifies), so it never reports a spurious `claim-failed`. A manual click
on an entry whose claim is already in flight is checked for that pending claim
before the proof and answers `claim-pending`, not `claim-failed`. Player-data
replacement forces the file and, where the platform permits it, its parent
directory; Windows directory-fsync refusal is covered by this cross-store
reconciliation.

Full admin progression resets use a second durable saga. SQLite first writes a
unique `PREPARED` player-reset intent containing the trusted Money database
identity and the completed-sell outbox head that reset read itself as its
cutoff. The cutoff lives only on the intent; it does not move the consumer
watermark. New claims are blocked for that UUID both in memory and inside the
claim transaction (`PLAYER_RESET_IN_FLIGHT`). Receipts at or below that
immutable cutoff remain auditable but cannot recreate discarded progress even
when their consumer delivery occurs later. Credits above the cutoff survive,
including ones consumed while reset recovery is still prepared; the
completed-reset audit records the consumer cursor and exact preserved
post-cutoff cents used for reconciliation.

The player-data leg (`resetChallengeProgression`) runs on Paper's main thread,
stale cache generations are rejected, and the reset data/proof snapshot must
become durable. The proof stores the reset operation UUID bound to the player
UUID. Replaying that same reset re-persists the current snapshot without
clearing again, so progress legitimately earned after the first durable reset
survives an unknown Challenge acknowledgement outcome or restart; the Key
award proof is carried over unchanged. A different reset UUID starts a new
reset. Only after that proof is durable does one SQLite transaction discard the
bounded unclaimed Challenge progress, append the exact reset audit and mark the
intent `COMPLETED`. Startup resumes every prepared intent before Challenges
become `READY`; an in-flight claim, source-identity conflict, cutoff
regression for the same player, invalid reset proof or ambiguous state makes
the reset fail closed and the admin never receives false success.

`/challenge reload` only switches between `READY` and `DISABLED`, and only once
startup has really reached `READY`. A `STARTING` or `FAILED` module keeps its
state and the sender is told so; a module disabled at startup never opened its
store, so enabling it needs a restart. If reload finds the store itself no
longer `READY`, the module becomes `FAILED` rather than `DISABLED`, so a full
wipe cannot mistake a broken store for one the owner switched off.

The old count-based Challenge progress is semantically incompatible with
Money cents and is never reinterpreted. Phase 3 starts clean progress at its
activation cutoff. Existing files such as `data/challenges/<uuid>.yml`,
`active-selection.yml`, collector/production files, and
`data/advancement-xp/daily-quests/` remain archival evidence and are not
deleted or loaded by the active runtime. Before upgrading a server that has
legacy Challenge/Quest data, back up the complete legacy Challenge/Quest config
and data set so the upgrade can be rolled back.

The old Quest and collector Java sources remain inert compatibility/archive
source only: no command, listener, menu, scheduler, setting, admin route or
progress grant wires them at runtime. The old Windows `*.yml.tmp -> *.yml`
Challenge save path is no longer used by active Challenge progress.

### Phase 3 local acceptance evidence

A local Java 25 / Purpur `1.21.11` acceptance run of Phase 3 used the
close-to-submit Sell flow and checked that:

- ExcellentEconomy registered only exact `keys`; `/money`,
  `/excellenteconomy:money` and `/quest` were absent, and existing
  ExcellentEconomy rows were unchanged.
- ShotzokCore Money and Sell Challenges reached `READY`; both SQLite
  integrity checks returned `ok`. The Sell catalogue loaded all `1,504`
  explicit positive item prices and PacketEvents projection enabled.
- Selecting one stone and one unrelated apple left both exact stacks in the
  authoritative inventory until close/Esc submitted the sale. The durable
  sale credited exactly `$0.02` once.
- The client received one `Sold your items for $0.02.` action-bar packet and
  no chat duplicate. Packet-only worth data did not appear in the
  authoritative inventory.
- Only the matching stone line credited `1` cent to the active
  `mining_stone` Challenge; the apple was audited but did not count.
- One manual claim produced one acknowledged award and a second click did not
  award again. (At the time the Challenge reward was AdvancementXP; it is now
  Keys, as described above.)
- After a graceful stop and restart, the stream remained `READY` at the same
  cursor, and the progress, claim, Money balance, receipt identity and award
  hash-chain proof were unchanged. Both stops drained all queued Challenge and
  Money work without forcing.

Phase 3 deliberately did not include `/pay`, the Auction House, `/rtp`
changes, the Settings redesign, a Vault provider or a price rebalance; those
came in later phases.

## Player Data Storage

AdvancementXP player data (legacy level/XP fields, the rewarded-advancement
set, and the Challenge Key award and reset proofs) lives in per-player YAML
files:

```text
plugins/ShotzokCore/data/advancement-xp/players/<uuid>.yml
```

Storage is async to keep the main thread free of disk I/O:

- Reads and writes go through an in-memory cache; the cache is the source of truth while the server runs.
- Cache mutations are main-thread-owned; immutable snapshots are written on a dedicated I/O thread (`shotzok-playerdata-io`) using bounded ordered replacement attempts. Per-player cache generations reject stale objects captured before an admin reset. Challenge XP award and player-bound reset idempotency proofs are serialized in the same snapshot.
- Player data is preloaded async on join.
- A name-to-UUID index is still built async at startup so offline-name lookups never scan every player file. Its only caller was the retired `/level` admin command, which is no longer registered.
- A normal server `stop` flushes all pending writes in `onDisable`. Only a hard kill (crash, process kill) can lose the last few seconds of unwritten progress.

The legacy level leaderboard data (`%advancementxp_top_...%` and `%advancementxp_position%` placeholders) comes from an async snapshot that refreshes every 30 seconds when data changed, so it can lag up to ~30 seconds; this keeps TAB placeholder refreshes free of disk scans. The Level board itself ships disabled.

Other important persistent files:

| Path | Contents |
| --- | --- |
| `data/settings/data.yml` | player Settings state, including durable `receive-payments`, `payment-chat-messages`, and UUID-based ignored-player lists |
| `data/challenges/sell-challenges-keys.db` | active Key-reward Challenge cycles, exact-cent progress, claims and reconciliation audit |
| `data/challenges/*.yml`, `data/challenges/collectors.yml`, `data/challenges/consumed-productions.*` | preserved legacy count/collector evidence; inactive |
| `data/advancement-xp/daily-quests/` | preserved legacy Daily Quest player data; inactive |
| `data/advancement-xp/players/<uuid>.yml` | legacy level/XP data, rewarded advancements, the last idempotent Challenge Key award proof and the player-bound Challenge reset operation proof |
| `data/alt-groups.yml` | Retired Alt Manager history; no longer loaded or changed |
| `data/alt-ip.key` | Retired private IP key; preserved, no longer used |
| `data/free-keys.yml` | Free Keys campaign history, current campaign, claim reservations and attribution stats |
| `data/reports/<submission-id>.yml` | local report/bug record and staff workflow state |
| `data/kill-rewards.yml` | killer/victim anti-farming history |
| `data/purchase-notifications.yml` | actionbar notifications queued for offline purchasers |
| `data/update-book-seen.yml` | last update-book edition shown to each player UUID |
| `data/analytics/analytics.db` | staff analytics: player UUID, last known name, first/last seen, join/quit times, hourly online and feature-use counts, daily Money supply, report send state (no IPs, no chat) |
| `data/economy/money.db` | internal `$` ledger plus Sell escrow sagas, item snapshots, transitions, receipts and outbox |
| `data/private/keyshop-provenance-v1.key` | owner-only HMAC key for current direct Keyshop item authenticity |
| `data/private/keyshop-provenance.established` | durable key-establishment marker; never remove it independently |

Back up the complete `plugins/ShotzokCore` directory as one unit while stopped.
In particular, `alt-groups.yml`/`alt-ip.key`, the two Keyshop provenance files,
`money.db` plus any WAL/SHM companions, `sell-challenges-keys.db` plus its
companions, and AdvancementXP player YAML files must remain together. Restoring
only one side of the Challenge/AdvancementXP claim proof intentionally blocks
future claims for the affected player.

## Leaderboards

Leaderboards are chest GUIs for the actual top lists.

`/leaderboards` can open the menu/dialog route, with chest GUI fallback where needed.

The legacy Level board (`levels`, shipped with `enabled: false`) reads from the async snapshot described under Player Data Storage.

Config:

```text
plugins/ShotzokCore/leaderboards.yml
```

Playtime uses one formatter across scoreboard, profiles (including Discord),
and leaderboards: `23h 59m` becomes `1d` at 24 hours, then `1d 2h 15m` as time
accumulates. Zero remainder units are omitted; offline statistics retain long
tick counts without integer truncation.

Shipped boards are Keys, Playtime, Deaths, Kills, Money and the other
configured vanilla statistics; the legacy Level board ships disabled. The Money board is `SHOTZOK_MONEY`, reads only the
bounded internal projection, excludes system/zero accounts, and never queries
ExcellentEconomy or Vault.

## Ranks

`/rank` and `/ranks` open the configured rank-perks menu. `/creator` opens the
Creator requirements page. `/checkrank` is the text status command: it reads
the online player's active direct LuckPerms group memberships and prefers the
calculated primary group. If the calculated primary group is only the default,
the active direct group with the highest LuckPerms weight is used instead.

A membership with an expiry is shown with its remaining time; a membership
without one is reported as permanent. An expired explicit primary membership
is never misreported as permanent. If LuckPerms exposes a non-default primary
group without a matching direct node, it is treated as a permanent calculated
primary group. Groups in `check-rank.ignored-groups` are not player ranks;
`default` is ignored by default.

`ranks.yml` owns the permission, ignored groups, display-name overrides,
duration units/separator/maximum parts and all `/checkrank` messages. The code
has matching defaults, so an existing live `ranks.yml` works before the owner
adds the new section. Reload those values with `/ranks reload`. The command is
player-only and accepts no arguments.

## Bank, Physical Cash And Dupe Review

`/bank` is a 27-slot chest GUI over the existing Money balance, with the shared
Money Shop palette and purchase layout, owner-configurable text/sounds
and Main Menu Back context. It introduces no separate bank currency. The new
strict `bank.yml` is installed only when absent; `/bank reload` and `/dupe reload`
validate a complete candidate and preserve the previous one on failure.

Defaults are physical $1,000 bills in stacks of 1–64, each with its own authenticated claim,
named `$1000 Bill(s)` by the configurable bill and withdrawal-preview templates,
5% daily collection-time bank tax, 3% `/pay` tax, a $1 million ender-chest cash limit
including containers, a 300ms cash-drop delay, and portal blocking only for
dropped cash/container entities. After a taxed `/pay` the sender sees the
`messages.payment-summary` action bar instead of the plain payment-sent one; it
offers `%gross%`, `%received%` and `%tax%` (abbreviated exactly, like $1m), their
`-exact` variants, and `%recipient%`/`%player%` for the player who was paid. Players carrying cash may travel. Daily tax
is charged at midnight UTC on the balance held at that moment, burned, and
compounds one collection at a time for offline accounts (see *Collection-time
tax* below). Initial activation is not retroactive. Rate changes begin at the next
UTC midnight. A rate scheduled for that midnight has charged nothing yet, so a
later `/bank reload` (or restart) the same day replaces it instead of being
refused: changing 5% to 3% and back to 5% cancels the pending 3%, and 5% to 3%
to 7% leaves only 7% for midnight. Effective policies stay immutable. Money
schema 12 narrows the append-only trigger accordingly: only the newest policy,
never the first, and only while no account has been processed (`accrued_at_ms`) up to its effective
time may be deleted. A reload is refused only when that is not the case (for
example account state written past it after a wall-clock rollback); the rate and the
collection period are then both kept. The period is applied on the Money
worker only after the rate was accepted, never ahead of it. Taxes are deleted from circulation, never collected by a player.

**Collection-time tax.** By design the tax is no longer time-weighted (an
earlier build weighted it by how long money was held). At every collection boundary the account is charged
`dailyBasisPoints × periodDays` on the balance it holds at that moment
(`BankTaxAccrual.advance`), capped at that balance; the sub-cent remainder is
carried in the stored accrual numerator to the next collection, also on an
empty account. How long money sat in the bank during the period is irrelevant:
a deposit made just before collection pays the full period rate, and money
spent before collection pays nothing. Nothing accrues between collections, so
nothing is reserved (`State.reservedCents()` is `floor(numerator / denominator)`,
which is 0 for every state written by this rule) and players can spend their
whole balance. Collections are idempotent across polling, restarts and the
background sweep: a boundary is charged once, offline periods compound one
collection at a time, and the rate in force when a boundary is reached applies
to it (a policy effective at the boundary itself applies from the next one).

The Bank menu's `%tax%` / `%tax-exact%` is `BankSnapshot.nextTaxCents`,
filled by `BankTaxSqlStore.snapshot` from `State.nextChargeCents(rate, period)`:
what the next collection will charge if the balance stays as it is (carry
included, capped at the balance). It rises immediately after a credit and falls
after a debit. `BankSnapshot.reservedTaxCents` still exists for the legacy
transition below; its 6-argument compatibility constructor sets
`nextTaxCents` to the reserved amount.

**One-time transition from the time-weighted rule.** An account row that
still carries whole cents accrued under the earlier rule keeps them reserved
until its first collection under this build, so debits, `/pay`, cash
withdrawals and admin `remove`/`set` still cannot spend them. A withdrawal
refused for that reason uses a separate message showing available money and
reserved tax from an authoritative Bank snapshot. At that first collection only
the sub-cent carry (`numerator mod denominator`) is kept: the old whole cents
are dropped (forgiven) and the ordinary charge on the balance at that moment
applies instead, never both. From then on the account follows the
collection-time rule and reserves nothing.
The collection period is configurable. `tax.daily-percent` alone keeps the
daily behaviour above. To charge per longer period, add both optional keys
(they are not in the shipped `bank.yml`; the code default is one day):

```yaml
tax:
  period-hours: 48        # multiple of 24, from 24 to 720
  period-percent: "3.00"  # charged per period; overrides daily-percent
```

Tax is charged only at every period boundary, which is every `period-hours / 24`
th UTC midnight counted from 1 January 1970 (for 48 hours: the midnights of
even-numbered epoch days), as `period-percent` of the balance held at that
boundary. Nothing is charged or reserved inside a period, so there is no
compounding inside it and a mid-period credit or debit simply changes what the
boundary charges. The Money database stores the rate per day, so `period-percent`
must split into whole 0.01% steps per day (3.00% per 48 hours is 1.50% per
day; 1.00% per 72 hours is rejected). The period is not stored in the
database: it is read from `bank.yml` before Money starts and on `/bank
reload` (applied together with an accepted rate); a change takes effect at the
next boundary of the new period and never charges an ended period twice. Bank lore and messages receive `%rate%` as the per-period
percentage and `%period%` as the period in hours, so a line such as
`&7Tax: &f%rate%% per %period%h` stays correct for any period.

When a posting (sell, `/pay`, auction purchase, cash, bounty) touches a player
whose midnight tax is still uncollected, the tax is posted as its own ledger
transaction *before* the outer transaction's header, so the tax always has the
earlier sequence number. Earlier builds collected it after the outer header,
which gave the tax a later sequence while its ledger entries were written
first; the integrity check then reported a healthy ledger as `CORRUPT` and
Money refused to start. The ledger replay in `MoneyIntegrityChecker` therefore
runs in insertion (`rowid`) order, which is the order balances were applied and
lets ledgers written by those builds start again without repair.
Optional `messages.tax-reserved` falls back to the configured
`insufficient-funds` message when absent, without modifying existing YAML.
A cash transfer refused because the credit would exceed the maximum Money
balance uses optional `messages.balance-limit`, a transient serial collision
uses optional `messages.retry`, and a transfer still pending uses the existing
`busy`; the first two are not in the shipped `bank.yml` and have code defaults.
Only genuinely invalid cash still shows `invalid-cash`.

Withdraw's 27-slot GUI mirrors Money Shop: cash preview at 13, Cancel at 4,
Withdraw with total at 22, and the same +/-1, 8, 16, 32 controls around the item.
Both menus use `ShopQuantity` for capped increases and exact, nonzero decreases.
The menu selects at most one cash stack (64 bills by default); plus buttons cap
at that limit and larger custom inputs are rejected without changing the selection. Clicking
the preview opens a custom money input (native dialog or chest/private chat).
Entering an amount returns to the GUI for confirmation; it does not move money.
Cancel returns to Bank, and completed withdrawals retain the selected amount.
All slots, steps, icons and labels remain owner-configurable.

The command takes a money amount (`/bank withdraw 90k`) and creates multiple physical
stacks when needed. `/withdraw [amount]` and `/deposit [bills]` are direct aliases
for the respective `/bank` subcommands, sharing their permissions, validation,
menus and transfer handling. `/deposit all` deposits every valid cash stack in the 36
storage slots in one transfer, and `/withdraw all` withdraws as many whole bills as the
available balance pays for and the inventory can hold (existing same-denomination
stacks are topped up first); `all` is tab-completed for both. Otherwise deposit
consumes only main-hand cash: no argument deposits
that entire stack; `/bank deposit 3` deposits exactly three bills and preserves
the remainder and all other slots. Success feedback shows the committed amount
after disk proof and ledger completion. Empty hands and invalid counts never
fall back to scanning the inventory. Legacy bundles remain whole-depositable.
New withdrawals create individual bills that support partial deposits.

Cash right-clicks deposit one bill from the main hand; sneak + right-click deposits
the entire held stack only. Offhand events never deposit twice. These clicks use
the same Bank permission, inventory barrier, authenticated claims and durable
playerdata proof as the commands. Legacy bundles require whole-stack deposit.

`/settings` → Economy → `sell-cash-payout` ("Sell Earnings as Cash") defaults on.
A live completed Sell receipt strictly above `cash.sell-payout-threshold` in
`bank.yml` (optional; `$1,000` fallback) converts whole bills using the existing
withdrawal transaction. A `$2,500.37` sale yields two default `$1,000` bills and
keeps `$500.37` banked; exactly `$1,000` stays banked. The configured denomination,
available funds and inventory space cap cash output; excess stays on the bank.
GUI sales and Sell Axe sales share this path; returning to the origin menu waits
for cash delivery. The sale's `+%total%` action bar is the only success feedback
for this internal conversion; direct withdrawals retain Bank feedback. The receipt
and Challenge earnings remain the full sale amount.
A sale-specific operation ID prevents duplicate withdrawals on repeated payout
requests. Offline players, busy inventory
transfers, a nonordinary open inventory, disabled Bank access or a restart before
cash preparation retain bank credit. Prepared transfers recover through the
existing cash journal; older receipts are never scanned to cash out old balances.
Owner Settings layouts are preserved; the new toggle is an explicit additive
entry for customized files. See `BANK-CASH.md` for deployment and fallback behavior.

Bank supports withdraw/deposit and separate persistent Shop/Auction
payment choices: Bank only (default), Cash only, or Cash then bank. The two choices
also appear in `/settings` → Economy (dialog and chest fallback); both menus use
the same playerdata PDC preference through `FundingPreferences`. Cash-funded
checkout freezes the purchase payload, proves cash removal in saved playerdata,
then converts cash and settles the purchase in one SQLite commit. Change goes
to the bank; if purchase settlement rejects, converted cash stays in the bank.
Existing purchase IDs and durable item-delivery flows provide retry/restart
recovery. Keys are unaffected. Cash and cash containers cannot be sold/listed.
If the cash prepare call fails without a result (storage exception, routing
conflict, refused queue admission or unknown commit), the player stays blocked
until storage answers for that exact operation: absent or rejected completes the
checkout unsuccessfully (`unavailable` or the rejection message) and releases the
player after the ordinary pending-cash scan; a prepared row resumes normally; a
failed lookup keeps the barrier and retries every second. On quit, a funding
checkout is forgotten only when no prepared, unresolved or held cash plan exists.
If the Bank module failed to start, every Shop/Auction purchase is Bank-only: the
cash step is skipped and the ordinary idempotent debit decides. A cash plan left
prepared by an earlier run keeps its reservation and settles the same purchase
operation idempotently once the Bank recovers, so its value can only land in the
bank.

Money schemas 10–11 store backing claims, pending inventory exchanges, tax state
and staff cases in the existing durable database; schema 12 only replaces the
tax-policy delete trigger (see the rate changes above). Cash may be redeemed only
once. Confirmed duplicate identities and their split/merge descendants freeze
together; forged authentication cannot freeze real claims. Individual bill identities
stay unchanged when stacks split or merge. Old bundle items remain redeemable.
New Bank actions only deposit or withdraw; normal inventory gestures split and
combine physical bills. Historical rebundle journals retain their recovery support.
The Bank menu abbreviates amounts (`gui.compact-numbers`, code default `true`, not in
the shipped file): the balance item's `%balance%`, `%available%` and `%tax%` (the next tax charge) render like
`$12.1m` or `$12k` (rounded down; `%balance-exact%`, `%available-exact%` and
`%tax-exact%` keep the full value), and the withdrawal `%total%` abbreviates only when
that loses nothing (`%total-exact%` is always exact). The bill `%denomination%`,
chat messages and cash item lore stay exact.
Any Bank menu button slot (`gui.<button>.slot`) and any quantity step
(`gui.steps.<n>.plus-slot`/`minus-slot`) may be `-1` to hide it; hidden buttons never
count as overlapping and can never be clicked. Other values must fit the 27-slot window.
Bank window titles (`gui.title`, `gui.amount-title`) accept `%tax-in%`: the time until
the next tax collection, shown as its two largest units (`1d 5h`, `5h 20m`, `20m`,
rounded up to a whole minute). Collections fall on fixed UTC-midnight boundaries every
configured period, so the value is the same for every account and needs no database
read. Unit suffixes are optional `gui.tax-countdown.day`/`hour`/`minute` (code defaults
`d`/`h`/`m`, not in the shipped file). The title is rendered when the window opens.
Cash item names show the denomination and lore shows the stack total. Ordinary inventory clicks, pickup and hopper moves partition
the identity list.
Cash bills use the visual enchantment glint (`cash.glint`, code default `true`
for existing strict owner files). This adds no enchantment and changes no cash
claim, denomination or authentication. The one-player-per-second Bank pass
updates older loose cash in online inventories, ender chests, cursors and open
real storage; pending cash transfers are skipped. Offline or unloaded cash
keeps its original appearance until encountered, and normal split/merge or
pickup reconstruction also gives physical bills the configured glint. Cash
inside a container item is updated after removal from that item.
Multi-slot drags of cash are always cancelled: Paper
restores the original cursor after a cancelled drag, so writing split stacks into the
slots during the event would leave every bill on the cursor as well. Physical bills
still spread like vanilla: on the next tick `CashStacks.spread` re-reads the restored
cursor and, only if it still holds exactly the dragged identities, moves one bill per
slot (right-drag) or an even share per slot (left-drag, remainder stays on the
cursor) into empty or same-denomination storage and hotbar slots, respecting the
64-bill cap and the ender-chest limit. Every transfer is planned before any slot is
written. Vanilla sends a one-slot drag as an ordinary click. Shift-click in the
player's own inventory moves cash between storage and the hotbar; from a container
it fills the player inventory in vanilla's quick-move order (hotbar right to left,
then storage bottom-right to top-left), so the client's predicted slot is where the
bills land unless they merge into an existing stack. The 2x2 crafting inputs remain
forbidden. Player pickup of cash is cancelled so identities can merge, and sends the
ordinary pickup animation and sound for the bills taken. Inventory Q, Ctrl+Q and
cursor drops throw cash forwards with the normal player pickup delay. These drops
respect the shared drop protections and configured delay (`cash.drop-delay-millis`);
a drop inside the delay shows the `drop-cooldown` action-bar message (optional key,
code default "Dropping cash has a short delay"). A rejected drop restores the original slot or cursor without duplicating bill identities.
Cash cannot be inserted into vanilla bundle items; chest and shulker storage
remain supported. A destroyed container (broken by a player, blown up, or a
chest/hopper minecart or chest boat destroyed) would spill cash through vanilla's
random 10-30 item split, and every piece kept the whole identity list with a smaller
count: the pieces could not be picked up and looked like duplicates. Once the
destruction is final (MONITOR, not cancelled) `CashGuards` takes each cash stack out
and drops it whole; vanilla spills only the other items. Shulker boxes keep their
contents inside the dropped item and are left alone. Cash never enters an entity: item frames, allays and armor stands
copy one item of a held stack with its whole identity list, so entity interactions
(`PlayerInteractEntityEvent`, `PlayerInteractAtEntityEvent`, armor-stand
manipulation) with cash or a cash container in the acting hand, and item-frame
placement of cash, are cancelled with the `restricted` message; taking cash back
out of a frame stays allowed. Copper golems split stacks off copper chests without
an inventory-move event, so Paper's `ItemTransportingEntityValidateTargetEvent`
refuses any golem source or destination container that holds cash.

`/dupe` uses a Reports-style 54-slot queue with Open/Investigating/Closed/All
filters, real previous/next navigation and a 27-slot case detail screen. Viewing
never assigns a case. Explicit actions provide assignment, evidence, paged staff
notes/history and financial review. Stack duplicates share a case through the
append-only schema-11 membership table. UUIDs stay in audit records; player-facing
identity fields render usernames (or Unknown player). Evidence locations and
events are wrapped in GUI lore, without dumping histories into chat. Native
text dialogs have a chest/private-chat fallback. Release, bank replacement and
status closure explain their effects and require a reason, an expiring confirmation,
permission and transactional case-version checks. Closing a case retains holds;
replacement consumes remaining backing only once.
Webhook alerts reuse the Reports dispatcher and `SHOTSURVIVAL_DUPE_WEBHOOK`.
The configurable rich embed shows case number, status colour, value, cash hold,
player usernames, assigned reviewer, readable detection evidence, latest update,
review command and an update timestamp. Dynamic values are escaped and mentions
disabled. Bounded fields remain within Discord's embed limits. Embed delivery
requests confirmation with `wait=true` before acknowledging the durable case
revision. Existing configs without `webhook.embed` keep their plain-text alert.
Invalid and frozen cash both use the red action-bar text `This cash is invalid`;
the staff evidence and cash protections are unaffected.

Personal and ender inventories are observed under their owner's UUID and slot.
An open ender chest or staff inventory/ender view is an alias of that storage,
not a second bill location; only world storage is scanned through the open
container view. Block storage is keyed by block position; chest boats and storage
minecarts (which report `CHEST` with the entity's live location) are keyed by entity
UUID, so a moving container is one location rather than a duplicate of itself.
Copies in different personal slots, owners or world containers
remain detectable. Bounded observation is not exhaustive detection of offline/unloaded storage.

The scan visits one online player per second. Bundle and container items
(shulker boxes, or a chest picked up with its contents) are read from their data
components, each container once per scan, and its children are handed down;
nested storage is followed four levels deep. A sighting keeps a live re-read of
its location, and a copy found elsewhere re-reads the earlier location before
anything is flagged, so a flag still requires both copies to exist at the same
moment. One scan call makes at most 1,024 item observations (plus the contents
of the slot it is in); a player whose storage holds more is finished on the
following calls before the next player is started. Cash recognition on hot
paths (hopper moves, item merges, spawns, scans) reads the item's tags through
Paper's read-only persistent-data view rather than cloning its `ItemMeta`, and
the one shared contents rule also counts cash inside any container item toward
the ender chest limit and the cash restrictions.
There is no automatic ban or unrelated item deletion. An ambiguous inventory
save or frozen unfinished transfer can hold the player pending staff review;
recovery never guesses a refund. For command syntax, deployment, recovery and
the exact detection limits, see [Bank and Cash operations](BANK-CASH.md).
`enabled: false` closes player Bank access without disabling registry protection,
recovery or recorded tax obligations. Existing live Settings files are preserved;
the additive shipped Bank button must be added explicitly to those files.

## Money Shop

`/shop` opens a 27-slot selector with Key Shop and Money Shop buttons, without
default lore. `/moneyshop` opens the 27-slot Money catalogue directly. The middle
row contains, in order: obsidian, end crystal, respawn anchor, glowstone, ender
pearl, golden apple, experience bottle, uncoloured shulker box, and ender chest.
The default product tooltip is just the green unit purchase price. This price
comes exclusively from `money-shop.yml`, never from Sell or Worth.

Shipped unit prices are $250 obsidian, $1,000 end crystal, $2,500 respawn anchor,
$250 glowstone, $50 ender pearl, $1,200 golden apple, $1,700 experience bottle,
$2,000 shulker box and $4,000 ender chest. These remain independent owner-editable
purchase prices. Defaults use the shared small-caps GUI titles, green
`&#80FF00` values and a bottom-left catalogue Back (slot 18); product and button
lore stays minimal. Prices are unquoted YAML numbers; exact quoted decimals
from existing files remain supported.

Selecting a product opens a three-row purchase view: Cancel above the central
product, Buy below with the exact total price, green +1/+8/+16/+32 panes on the
right and red -1/-8/-16/-32 panes on the left. New purchases are capped at **16
ender pearls**, and 64 of every other product. Every plus button remains visible
below that product's limit and caps its result there (1 pearl +32 becomes 16;
44 obsidian +32 becomes 64); all plus buttons disappear at the limit.
The preview, displayed total and purchase validation share this product limit.
Minus buttons appear only if their exact result leaves
at least 1 item. The initial quantity is 1; the central
preview count tracks it. Invalid/zero/negative quantities are also rejected by
the transaction and journal layers, not just hidden in the GUI. Buttons have
no default lore. The entire purchased quantity must fit; pearls use their
natural 16-item stack limit and shulkers remain unstackable. Insufficient space
sends `free up inventory space` to the action bar before any debit. Items are
plain vanilla stacks without custom name, lore or PDC; existing matching
vanilla stacks merge, and normal packet-only Worth still appears in inventories.
Shop preview/control markers suppress Worth on all menu icons and never enter
delivered items. Shift, drag, number-key, offhand and double-click extraction
cannot move menu icons.

Buy retains both the same screen and selected quantity for repeated orders.
This applies to Bank, Cash and Cash-then-bank funding. Cash removal may keep only
the player's currently tracked Money Shop purchase screen open; quantity changes,
Buy and navigation wait for the cash barrier to clear. Other containers and
inventory owners still defer the transfer. A completed cash purchase does not
reopen a screen the player closed, and Escape-to-hub waits for both cash and
product-delivery barriers.
Cancel navigates back to products. The catalogue Back button appears only when
opened through `/shop`, and returns to that selector. This origin survives the
purchase screen and Cancel; Escape from either screen also returns to `/shop`.
Direct `/moneyshop` has no catalogue Back button and Escape closes normally.
Programmatic menu transitions, reload, death and disconnect never trigger an
Escape return; a pending delivery barrier delays it until inventory opens are
safe. A newer open inventory is never replaced by the delayed return. Closing
or navigating away does not revoke an already accepted purchase. There is one
outstanding purchase per player, so clicks while settlement is pending cannot
duplicate the debit. The GUI does not access SQLite synchronously.

### Money Shop settlement and recovery

Money schema v7 adds only the version-aware `money_shop_sink` sink account,
with the existing verified pre-upgrade backup. `MONEY_SHOP_PURCHASE` debits the
player into this sink through the authoritative serialized ledger. It cannot
use auction tax, Key currency, Sell sources, or produce Sell Challenge receipts.
Prices and totals are exact `MoneyAmount` cents with checked multiplication.

`data/money-shop/<player UUID>.purchase` is a bounded, checksummed, atomic and
fsynced journal of the latest purchase per player. `PENDING` records the exact
operation UUID, player, material, quantity and total before submitting the debit.
Persisted orders retain the original 1..64 recovery envelope, including pearl
orders accepted before the 16-per-purchase limit. They are never truncated or
rejected retroactively, and do not bypass the limit on new purchases.
An unknown commit, disconnect or shutdown retries only that same immutable
payload. A confirmed debit advances to `PAID`; if inventory space changed while
the debit was pending, the paid delivery stays recoverable until the full order
fits. The `inventory-full` message and its cue are sent once per paid order,
not on every five-second recovery retry, and are re-armed when the player
rejoins. No guessing, partial grants or speculative refunds occur. A debit that
fails or returns a non-definitive status keeps the order `PENDING` and retries the
same operation every five seconds; the player gets the `unavailable` message once
per operation, not once per retry.

Before inventory writes, `INTENT` persists a hash of the original storage slots.
Delivery writes a full-fit plan of clones, then a receipt on the **player**, not
the items, and requests a playerdata save. The shared bounded off-main verifier
must read the exact shop UUID, `MONEY_SHOP_DELIVERED` phase and manifest back from
the primary playerdata file before the journal becomes `DONE`. `saveData()` alone
is not proof: Purpur can swallow save failures. Inventory/interaction, movement,
combat, death drops and commands are guarded during this short read-back barrier.
A failed/ambiguous read-back retains `INTENT` and the guard for staff recovery.
After restart,
a matching receipt completes without granting twice; an unchanged before-image
can retry delivery. A mismatched image without a receipt is held for manual
reconciliation and leaves all items untouched. This uses the same verified
playerdata boundary as Sell; conflicting external playerdata edits or storage
failures must not be repaired by deleting the journal. Keep Money, journals and
playerdata backups together. Ordinary recovery checks online players every five
seconds and waits while dead or viewing another module/world-container inventory
to avoid interfering with escrow flows. Event inventory ownership (including
pending restores and spectators), Sell transfers and Auction barriers also defer
delivery, even when the player has an ordinary CRAFTING view or has already
teleported back to survival. A paid order remains PAID until that other ownership
ends, then normal recovery can deliver it once. Offline playerdata is never edited.

`money-shop.yml` owns all presentation, permissions, sounds, slots and product
unit prices. It is created only when missing, strictly read thereafter, and
removed products are never restored. `/moneyshop reload` validates a whole
candidate before closing old menus and publishing it; invalid candidates retain
the previous configuration. Already accepted purchases keep their original
snapshotted price/material. Default `shotzokcore.moneyshop.use` is granted to all;
`shotzokcore.moneyshop.reload` defaults to operators. Bundled price/presentation
changes do not overwrite existing live configs; owners apply reviewed edits
and use the module reload. There is no runtime coupling to Sell or automatic
repricing rule.

## Keyshop

Command:

```text
/keyshop
```

Aliases:

```text
/keys
```

Currency comes from ExcellentEconomy, usually `keys`.

Direct `/keyshop` (or `/keys`) has no root Back button. Entering through `/shop`
shows root Back to `/shop`; Escape from the root, a category, featured items or
purchase confirmation also returns to `/shop`. Internal Back/Cancel buttons
still navigate within Keyshop and retain the entry origin. The existing
`__menu` route retains its Back/Escape return to the main server menu. Menu
transitions, disconnect and shutdown do not schedule an Escape return, and a
delayed purchase refresh cannot replace a screen the player has already left.

Keyshop supports:

- tag colors
- suffixes/tags
- gear
- featured items
- free launch items
- `still-buyable: false` for limited items that remain equippable when owned
- purchase confirmation screen (only a plain left or right click confirms -
  Bedrock taps arrive as left clicks through Geyser - and each confirm screen
  spends at most one purchase, so a double-click landing before the next-tick
  refresh cannot buy twice)
- click equipped item to unequip
- sound feedback
- permission-gated timed key reward for ranks

Every shop screen acts only on `LEFT`, `RIGHT`, `SHIFT_LEFT` and `SHIFT_RIGHT`
(right-click previews a cosmetic). `DOUBLE_CLICK` - which arrives straight
after the `LEFT` of the same double-click - number-key, drop, middle and
offhand-swap clicks are ignored. A purchase or equip toggle that runs without a
confirm screen (`confirm.enabled: false`, or an owned cosmetic) is also
debounced per player for 350 ms, so a fast second click on the not yet
refreshed screen can neither buy gear twice nor toggle a cosmetic straight back.

Shop-icon text with code defaults that owners may add (not in the shipped
file): `status.cost-format` (`"%price% keys"`, the `%cost%` value of a paid
product) and `category-menu.lore.fallback` (`["&7Cost: &e%price% keys",
"&7Status: %status%"]`, used when a state's lore list is empty or absent). Both
are shop presentation only; issued-item lore is part of the signed fingerprint
and is never built from them.

`/keyshop reload` also recovers a Keyshop whose `keyshop.yml` failed validation
at startup: a valid file brings the whole shop up (menu, placeholders, timed
reward), and a rejected file tells the sender the reason
(`messages.reload-failed`, code default `"&cKeyshop reload rejected: %reason%"`)
instead of returning silently. The previous validated config, if any, stays
active on a rejection.

### Cosmetic Items

Tag colors and suffixes/tags use LuckPerms meta and permissions. Tag colors are stored as a custom meta value (`luckperms.name-color-meta-key`, default `shotzok-name-color`; legacy key name kept for compatibility) instead of an LP prefix, so they do not replace the player's rank prefix or color the player's name. Applying a selected tag color recolors only the text inside a configured `[Tag]`; the configured formatting of the opening and closing brackets is retained, so the shipped `&8` brackets stay dark.

PlaceholderAPI behavior:

- `%shotzokcore_tag_color%` / `%shotzokcore_name_color%` - active tag color.
- `%shotzokcore_suffix%` / `%shotzokcore_tag%` - active tag with the selected tag color applied.
- `%shotzokcore_raw_suffix%` / `%shotzokcore_raw_tag%` - active tag exactly as stored in LuckPerms.
- `%shotzokcore_chat_name%` - player name plus the colored tag. The player name itself is not colored by the keyshop tag color.

Timed key reward:

```yml
timed-key-reward:
  enabled: true
  permission: "shotzokcore.keyshop.minute-key"
  interval-seconds: 60
  amount: 1
```

The reward is deposited through the ExcellentEconomy API, so ShotzokCore does not send a chat message or play a sound for it.

Example:

```yml
suffixes:
  builder:
    name: "&8[&bBuilder&8]"
    material: "BRICKS"
    price: 100
    value: " &8[&bBuilder&8]"
    permission: "shotzok.keyshop.suffix.builder"
    slot: 12
    still-buyable: true
```

### Gear Items

Authenticated gear must use the direct structured form. Legacy command-backed
definitions may remain archived in owner config, but the secure purchase flow
refuses them before charging because ShotzokCore cannot authenticate the item
created by another command/plugin:

```yml
gear:
  golden_apples:
    name: "&6Golden Apples"
    material: "GOLDEN_APPLE"
    price: 75
    amount: 8
    stack-with-vanilla: true
    commands: []
```

`stack-with-vanilla: true` delivers the exact vanilla material and amount,
without a custom name or private provenance, so it merges with ordinary items
already in the inventory. It is accepted only for plain stackable commodities:
no enchantments, armor trim, issued-item lore, commands, expiry, block budget,
or hidden-enchantment state may be present. TNT, end crystals, obsidian and
golden apples use this mode in the shipped catalogue. Their shop icons still
show the configured product names.

For compatibility with an owner's existing live `keyshop.yml`, an absent
`stack-with-vanilla` value is inferred as enabled for the same safe commodity
shape; explicitly setting it to `false` opts out. Existing signed/named copies
of these products remain valid against their legacy current template. This is
deliberate: removing that template would make already-issued items stale even
though newly purchased copies are vanilla.

Structured enchanted gear:

```yml
gear:
  diamond_pickaxe:
    name: "&bDiamond Pickaxe"
    material: "DIAMOND_PICKAXE"
    price: 150
    amount: 1
    enchantments:
      efficiency: 5
      unbreaking: 3
      fortune: 3
      mending: 1
    commands: []
```

Armor gear may additionally define an exact vanilla armor trim. Both values
are required when `trim` is present; short vanilla names and namespaced keys
are accepted:

```yml
gear:
  trimmed_chestplate:
    name: "&dSpire Chestplate"
    material: "NETHERITE_CHESTPLATE"
    price: 750
    amount: 1
    trim:
      pattern: "spire"
      material: "amethyst"
    enchantments:
      protection: 4
      unbreaking: 3
      mending: 1
    commands: []
```

The trim is applied to both the GUI preview and the delivered item. Unknown
registry keys, incomplete trim definitions, and trims configured on non-armor
items make that direct gear product unavailable before any Keys are charged.
The trim is included in the authenticated item template, so changing it makes
older product signatures stale for the renamed-item Sell exception.

For authenticated/customized gear, the plugin validates the exact Material,
physical stack amount and every enchantment and optional armor trim, builds the
item directly with its configured product name, applies current HMAC
provenance, proves the signature, reserves one full-fit inventory slot, and
only then withdraws Keys. Plain `stack-with-vanilla` commodities take the
restricted vanilla path described above. The GUI and confirm screen show
configured enchantments in lore and give the preview item a glow. Changing or
removing the product template makes earlier signatures stale for the
authenticated named-item Sell exception; it does not delete the player's
legacy item.

### Timed Gear

`expires-after-hours` gives a gear product a lifetime. `0` or an absent value
means the item never expires, which is what every product shipped before this
feature does. The shipped mythic axe uses `24`; the Sell Axe uses `15`, and the
mythic pickaxe uses the block budget described below:

```yml
gear:
  mythic_axe_prime:
    name: "&#FF8C00ᴍʏᴛʜɪᴄ ᴀxᴇ"
    material: NETHERITE_AXE
    price: 900
    amount: 1
    hide-enchantments: true
    expires-after-hours: 24
    item-lore:
      - "&8ᴛʀᴇᴇ ᴅᴇꜱᴛʀᴏʏᴇʀ"
    enchantments:
      efficiency: 10
```

Purchase stamps an absolute instant, not a remaining duration, so the item
keeps counting down while its owner is offline and wherever it ends up - an
ender chest, an Auction House listing, another player's inventory. That instant
is signed into the provenance claim as an optional suffix: an item without an
expiry produces byte-identical signature bytes to how it did before timed gear
existed, so no item already in a player's hands was invalidated. Editing or
stripping the expiry tag fails the whole signature rather than silently
producing a permanent item. The same failure would leave an anvil-, grindstone-
or smithing-edited item unreapable, so those workstations produce no result for
any item carrying Keyshop provenance tags (see `KeyShopTamperGuard` under
Sell eligibility).

`KeyShopProvenanceService.CURRENT_VERSION` is deliberately *not* bumped for
this feature. It is hashed into the template fingerprint, so raising it would
change every issued item's fingerprint and invalidate every mythic item players
already own. `EXPIRES_AT_KEY` is likewise stripped inside `templateFingerprint`,
because the expiry is per purchase while the fingerprint identifies the
catalogue template.

Before any Keys are spent, the shop icon and the confirmation screen carry a
notice for any product with a lifetime:

```yml
timed-gear:
  shop-notice:
    enabled: true
    format: "&c⚠ ᴇxᴘɪʀᴇꜱ %hours% ʜᴏᴜʀꜱ ᴀꜰᴛᴇʀ ᴘᴜʀᴄʜᴀꜱᴇ"
```

`%hours%` is the product's own `expires-after-hours`, so one line covers every
timed product. It is appended by `KeyShopMenu` to the **display icon only** and
is deliberately not part of `item-lore`: the issued item's lore is hashed into
the provenance template fingerprint, so putting the notice on the real item
would change that fingerprint and make every mythic tool already in a player's
hands fail `verifyCurrent` - permanently unsellable on `/sell` and unlistable
on `/ah`. It is presentation, for exactly the same reason the countdown is.

This matters because the countdown only exists once the item has been bought,
and because the shipped gear's own lore says "ɴᴇᴠᴇʀ ᴅᴜʟʟꜱ", which describes its
durability but reads as a promise of permanence. The notice is what corrects
that, and it is the only warning a player sees while the Keys are still theirs.
It also renders through the ordinary menu path rather than through packet
projection, so it survives PacketEvents being absent.

The countdown, after purchase:

```yml
timed-gear:
  expiry-line:
    enabled: true
    format: "&c⚠ Expires in %time%"
```

The shipped default is styled as a warning rather than as ordinary lore,
matching the `&c⚠ UNSAFE` treatment `tpa.yml` gives an unsafe destination, so
the two things on this server that can cost a player something read the same
way.

`%time%` renders as `23h 41m`, `41m 12s` or `12s` - two units at most, largest
first, and seconds are hidden while hours remain because the tooltip only
refreshes when the client is next sent that slot. `KeyShopConfig.expiryLine()`
reads optional unit suffixes, `timed-gear.expiry-line.units.day/hour/minute/second`
(code defaults `d`/`h`/`m`/`s`, not in the shipped file), and
`KeyShopExpiryLineConfig.renderRemaining(millis)` applies them;
`KeyShopExpiryProjector` renders the countdown through it. The line is added to the
outbound packet by `KeyShopExpiryProjector` and is **never** written into the
item's real lore: lore is part of the signed template fingerprint, so a lore
rewrite would break provenance and the item would quietly stop being sellable
and listable. A broken `format` falls back to the shipped default with a
warning rather than taking packet projection down.

It shares the single PacketEvents listener with the Sell worth projection, but
shares nothing else with it. Either feature being enabled starts the listener,
and Sell readiness gates only the worth line: with `/sell` down, its catalogue
unloaded, or the Money service not `READY`, the countdown and the block counter
still render and the listener logs that it is running for the countdown alone.

That separation is the point rather than a convenience. Destruction is
unconditional - the reaper is registered whatever else is up - so a countdown
that disappeared whenever Sell was down would let gear run out with no visible
warning, and the Auction House no-refund rule is justified by the countdown
being on the item. Only PacketEvents being absent removes it entirely, and that
case is logged as losing the countdown rather than as a Sell problem.

The creative-inventory security check lives on the same listener and is
likewise independent: it keeps rejecting packets that carry authenticated item
data even when there is no Sell catalogue behind it, because a dupe hole that
opens whenever `/sell` is down is still a dupe hole. The listener is therefore
registered whenever PacketEvents is present; with `worth-projection.enabled:
false` and the countdown disabled only its outbound projection is switched off.

#### Block budgets

`expires-after-blocks` is the other way a product can be limited. The shipped
mythic pickaxe uses it *instead of* a timer - it lasts until it is mined out,
however long that takes:

```yml
gear:
  mythic_pickaxe_prime:
    material: NETHERITE_PICKAXE
    price: 900
    expires-after-blocks: 3500
```

The two limits are independent. A product may carry either, both - in which
case whichever runs out first ends it - or neither, and the shop discloses
whichever it has.

Every block break counts, not only the ones a pickaxe is the right tool for.
That is deliberately the crude reading: it is the only one a player can predict
without knowing which blocks the server considers pickaxe work. The charge is
taken at `MONITOR` with cancelled events skipped, so a swing another plugin
vetoed never costs a block, and the block that spends the last of the budget is
the block that destroys the tool.

**The budget is signed; the tally is not.** This is the one place timed gear
and budgeted gear genuinely differ. An expiry is a fixed instant, so it can be
signed once at purchase and never touched again. A tally changes on every
swing, and a signature over a changing value would have to be recomputed on
every swing - which would make the item a different item each time, and would
mean a full serialization plus SHA-256 and HMAC per block broken. So
`BLOCK_BUDGET_KEY` goes inside the signature and `BLOCKS_USED_KEY` sits outside
it, with both stripped from `templateFingerprint` - the tally above all, since
leaving it in would break the signature on the first swing and quietly make the
pickaxe unsellable and unlistable halfway through its life.

Vanilla durability damage is also normalized out of the template fingerprint.
It is legitimate mutable tool state, not owner-authored product identity. If it
were bound, a real pickaxe would stop verifying after its first durability hit
and the fail-closed reaper would leave it stuck at `0 blocks left`. Material,
name, lore, enchantments, model data, custom data, the signed budget and every
other component remain protected; changing any of those still invalidates the
item and never authorizes destruction.

What that buys and what it costs:

- The ceiling cannot be raised. Editing `BLOCK_BUDGET_KEY` fails the whole
  claim, and an item whose claim does not verify is never destroyed *or*
  honoured - it simply stops being recognised as shop gear.
- Editing `BLOCKS_USED_KEY` down does extend the tool. It requires the ability
  to write item NBT, which on this server means operator or creative access. A
  player-crafted pickaxe carrying a used-up tally is never acted on at all,
  because the signature check still has to pass first.
- Because the shipped pickaxe has no timer, that tally is a long-lived target
  rather than a 24-hour one. Adding `expires-after-hours` alongside the budget
  closes that window if it ever matters.

The remaining count renders through the same packet-only path as the countdown,
configured beside it:

```yml
timed-gear:
  block-line:
    enabled: true
    format: "&c⚠ %blocks% ʙʟᴏᴄᴋꜱ ʟᴇꜰᴛ"
```

Both limit tags are collected in a single bounded traversal of the outbound
item's custom data rather than one walk per tag, because this runs per item per
packet on the connection thread. A saturated or tampered tally renders as
`0 blocks left` rather than a negative number. The tally is written at purchase
so the first look reads `3500 blocks left` rather than nothing.

Keyshop config version 2 inserts the `timed-gear` expiry, block-budget and shop
notice presentation leaves once into an older live file. The migration backs
up before writing and does not restore a leaf removed after version 2.

Expired gear is destroyed by a once-per-second online sweep and immediately
wherever it is next actually looked at:

| Route | Catches |
| --- | --- |
| Block break | Charges the swing, then the tool in the main hand mid-swing |
| Hotbar slot change | Gear the moment it is selected |
| Inventory click | The clicked slot, the cursor, and a hotbar swap target |
| Inventory/ender chest open | The player's inventory and the opened container |
| `/sell` submit | Anything put in the Sell window |
| Auction House browse render, purchase, delivery | Listings and escrowed claims |

The online sweep covers each player's complete inventory, ender chest, real
cursor item and currently opened real container. It starts one tick after
enable, so already circulating signed gear that has reached `0s` is removed
without waiting for a click or slot change. Shulker-box contents are rewritten
losslessly: only independently signature-verified spent gear is removed; the
shulker remains and every valid stored item stays unchanged in its original
slot. This includes a shulker held on the cursor and opened chest boats,
storage/hopper minecarts and horse storage. Plugin-menu display clones remain
excluded by holder.

The sweep runs every tick rather than all at once: each one-second round
snapshots the online players and every tick sweeps an even share of them, at
most `ceil(online / 20)` players per tick. Each online player is still swept
once per second at a stable point in the second; a player who joins mid-round is
first swept by the next round (within two seconds) and one who leaves is skipped.
Before a shulker is cloned and decoded into a block state for the lossless
rewrite, its stored items are read straight from the item's container component
and run through the same spent-gear test. Only a shulker that holds spent gear
pays for the rewrite, and the rewrite still re-decides every slot on the stacks
it writes, so the pre-check never removes anything by itself and an unreadable
shulker is left untouched. A shulker holding no Keyshop gear costs a component
read per sweep instead of a clone, a meta copy and a block state.

Expiry mutations defer while Shop, Sell or Auction owns a player's inventory
transfer, including an open native Sell session. They also respect Sell Axe
chest journal locks, even before an inventory-open event is cancelled. This
preserves the exact snapshots used to prove storage and recovery; the next
safe sweep removes spent gear after the transfer releases its lock. A genuine
Sell Axe that expires between sweeps still cancels the chest break and starts
no sale, so expiry cannot accidentally destroy the container.

Because the block charge must not write to a held inventory, a block break is
instead **cancelled** (at `HIGH`) while such a transfer holds the player and
the main-hand tool is signature-verified gear carrying a block budget or an
expiry. Otherwise a bank recovery hold or an uncertain Auction delivery would
let a budgeted pickaxe mine for free, and a timed tool keep working past its
expiry, for as long as the hold lasted. Nothing is charged or destroyed; the
tool works normally the moment the hold is released. A stack whose limit tags
do not verify is not honoured as limited gear and is not refused; a
verification that throws refuses that one break, never the item.

The block-break and hotbar hooks exist because the inventory routes alone do
not cover a player who is online and mining continuously: without them an
expired tool would keep working until they happened to open something. Outside
a transfer hold (above) the break itself is not cancelled - that would read as
a broken tool rather than an expired one.

There is no offline playerdata access and unopened world containers are not scanned.
Every removal goes through the signature-verifying provenance service, so a
player-crafted item carrying a lapsed-looking tag but no valid signature is
left alone; an unverified item is never destroyed on a guess. Only real world
containers and the player's own ender chest are swept, and only clicks in those
or in the player's own inventory act - the decision is made by inventory holder
rather than by `InventoryType`, because a plugin menu built with
`createInventory` also reports type `CHEST` and its icons must not be deleted
underneath it.

Every destruction is reported, through whichever message matches the limit that
actually ran out:

```yml
messages:
  gear-expired:
    text: "&#FF8C00%item% &7expired and crumbled to dust."
    delivery: CHAT
  gear-worn-out:
    text: "&#FF8C00%item% &7broke after its last block."
    delivery: CHAT
```

They are separate keys because telling a player their pickaxe "expired" when
they mined it to the last block is simply the wrong explanation, and a wrong
explanation reads as a bug. The reason is derived from the item at the moment
it is announced rather than threaded through every removal path.

`%item%` is the item's display name as plain text, so it takes the colour used
in the message instead of pasting raw formatting codes into chat. The same pair
covers all of the routes above, so gear lost to `/sell` or to an Auction House
claim is explained identically to gear lost in the inventory. Gear found in
several slots at once is reported once per distinct item rather than once per
stack. Removing either key makes that destruction silent rather than sending
the raw key name.

While valid, timed gear behaves like any other signed Keyshop item: it is
tradeable on `/ah` and `/sell` pays the plain material price for its Material,
exactly as an unenchanted counterpart would.

Auction House interaction with an item that runs out mid-listing:

- The listing leaves Browse and cannot be bought. Expiry is re-checked on the
  authoritative re-read immediately before settlement, so gear that runs out
  while a buyer sits on the confirm screen still costs nothing and posts no
  Money.
- The row stays `ACTIVE` in SQLite, so the seller can still cancel it from
  Yours; otherwise the normal listing-duration expiry resolves it.
- A seller return or buyer delivery for expired gear completes the escrow saga
  with nothing handed over, and a full inventory does not block it. Leaving the
  claim `PENDING` would strand a delivery the ledger can never complete.
  `completeDelivery` derives its proof from the delivery row itself, so no
  playerdata marker is written for a discard - there is no item to prove - and
  a crash before that commit simply leaves the claim `LEASED` to be discarded
  again on the next attempt.
- Listing gear that has already expired is refused up front with
  `EXPIRED_GEAR`, rather than accepting it into escrow and returning nothing.
- A buyer who paid and had not taken delivery before the expiry receives
  nothing; the live countdown on the item is the warning. There is no refund
  path, which would mean clawing Money back from a seller who may already have
  spent it.

## PvP Kill Rewards

Killing another player deposits ExcellentEconomy keys directly into the killer's balance:

- default reward: `10` keys
- ranked reward: `20` keys
- ranked permission: `shotzokcore.kill-rewards.rank`
- Survival+ players with `shotzokcore.keyshop.minute-key` automatically receive the ranked reward

Anti-farming is the per killer/victim pair limiter and nothing else. With the
shipped `kill-rewards.yml`:

- at least 60 minutes between rewarded kills of the same victim
  (`anti-farming.same-victim-cooldown-minutes`)
- at most `anti-farming.max-rewards-per-victim` rewarded kills of the same
  victim in a rolling `anti-farming.window-hours` window - configurable,
  shipped as 1 per 24 hours
- history persists across restarts in `plugins/ShotzokCore/data/kill-rewards.yml`

**Alternate accounts are not restricted.** There is no IP, linked-account or
alt-manager check: a player killing their own alt is limited only by the same
pair cooldown and window as any other pair. This matches Bounties, which also
applies no alt restriction by design.

All amounts, permissions, messages, sounds, cooldowns, and limits are configurable in `kill-rewards.yml`. The `shotzokcore.kill-rewards.bypass` permission bypasses protection and defaults to false.

Rewards are paid in the one Keys currency, `keyshop.yml` `currency`
(`ShotzokCorePlugin.keyCurrency()`). The older `rewards.currency` option is still
accepted in owner files but ignored; when it names a different currency the
server logs one warning at startup. While Keyshop is not loaded the Keys
currency is blank and a kill reward fails as `economy-unavailable` rather than
paying into a guessed currency.

The death listener runs at `MONITOR` and skips cancelled deaths, the same as
Bounties: a death another plugin cancelled pays nothing and consumes no
anti-farming slot.

The history file is parsed strictly. If it exists but cannot be parsed, a
verified copy is written to `data/backups/`, the original is never overwritten
by that uptime, every kill (bypass included) answers with
`history-unavailable` and pays nothing, and a SEVERE log says to repair the
file and restart. Before this, an unparseable file loaded as empty and the
first kill's rewrite erased the history.

Deaths inside a managed event world pay no kill reward. That rule lives in one
place, `DeathRewardPolicy.excluded`, which Bounties uses as well.

## Bounties

Players place Money bounties on each other and collect them on death. Every cent lives in
the authoritative ShotzokCore Money ledger; nothing is ever held only in memory.

### Commands

| Command | Behaviour |
| --- | --- |
| `/bounty`, `/bounties`, `/bountis` | Open the public Bounties GUI. `/bountis` is a deliberate typo alias. |
| `/bounty add` | Open the adaptive Add Bounty input flow. |
| `/bounty add <player> <amount>` | Place a bounty immediately after validation, with no extra confirmation screen. |

Targets resolve case-insensitively from local server history only. Players who have joined
before are resolvable while offline, and no Mojang or other network profile lookup is ever
performed. An unknown name fails with the configurable `unknown-player` message. Placing a
bounty on yourself is allowed.

Amounts accept exact ordinary values and case-insensitive compact suffixes: `100`,
`100.25`, `1k`, `100k`, `1.5m`, `10m`, `1b`. Parsing runs entirely through whole-cent
arithmetic with checked overflow — no `double` or `float` is involved at any point — and
rejects signs, exponents, `NaN`, grouping separators, excess precision, zero, negatives and
anything outside the configured or ledger limits. Auction and Bounty share one parser
(`CompactMoneyParser`) so their rules can never drift apart.

### Payout attribution

Exactly one recipient receives the **complete** bounty in a single settlement. There is no
tax, no fee, no assist and no split. The order is:

1. A valid recent player attacker other than the victim receives the full bounty.
2. Otherwise, if the attributed attacker is the victim, the victim receives it.
3. Otherwise — no valid player attacker at all — **the dead player receives their own
   bounty** (a deliberate design decision). This deliberately covers environmental deaths, mobs,
   fall damage, lava, `/kill` and ordinary suicide.

Attacks are tracked by UUID for a configurable last-attacker window (default 60 seconds),
covering direct hits, projectiles by their shooter, and indirect player-caused damage such
as TNT, lingering clouds and tamed pets. That attacker rule is `PlayerAttackers` in core,
shared with Vanish's Hit entities gate, so what Bounties credits and what vanish blocks can
never drift apart. This is what makes knockback work: punching someone
into the void still credits the attacker when the victim dies seconds later with no further
damage. An attacker outside the window is not credited, and self-hits are never recorded.

**Alternate accounts are intentionally allowed to collect one another's bounties.** No IP,
linked-account, household or alt-manager restriction is applied anywhere. Self-claim
defaults ON. Both are configurable policy switches, not detectors.

**A kill by a vanished player settles nothing** (`VANISHED_KILLER`). If the credited
attacker is a vanished staff member (Hit entities on) at the moment of death, no Money
moves, no claim or victim message is sent and nothing is broadcast, because the payout
broadcast would name the hidden staff member. The bounty is deliberately *not* paid to the
victim either, which would let staff clear someone's bounty for them: it stays active for a
later death. The attacker record is still cleared and the skip is logged. Vanish also
suppresses that death message (see Staff Vanish).

When a target holds no bounty, no Money transaction occurs and no payout message is sent.
A death inside a managed event world never settles a bounty: the bounty stays active
for a later death outside the event. This is the same `DeathRewardPolicy.excluded`
check PvP Kill Rewards uses, so the two can never disagree about event deaths. The
victim's last-attacker record is still cleared on that death.
A bounty payout is not `/sell` earnings: it writes no Sell saga, receipt or outbox row, so
it can never progress a Sell Money Challenge, and it never touches Keys or ExcellentEconomy.

### Authority and transaction invariants

Bounty storage was added by Money schema migration **6** (`bounty-escrow-ledger`) in the
shared `money.db`; `bounties.yml` is at config version **2**.

The loader also accepts the accidentally published Bounties config version `3`
marker without rewriting it; that release added only optional directional
sound leaves. Auction House applies the same compatibility rule to the
accidentally published version `15` marker while its canonical version remains
`14`.

Bounty value is held in an internal double-entry system account, `system:bounty_escrow`
(`BIDIRECTIONAL`), introduced by migration 6 alongside `bounty_aggregates`,
`bounty_contributions` and `bounty_payouts`.

Placement is one SQLite transaction that atomically debits the contributor, credits the
escrow, appends the immutable contribution record and advances the target aggregate.
Settlement is one SQLite transaction that atomically claims the current aggregate version,
clears that exact version, debits the escrow, credits the recipient — offline recipients
included, their account is created inside the same transaction — and appends the immutable
payout record. Commands, GUIs and listeners reach storage only through the typed
`BountyPersistenceService`; none of them touch JDBC.

**Reconciliation invariant.** Three independently computed figures must agree exactly:

```
SUM(bounty_aggregates.total_cents)
  == SUM(bounty_contributions.amount_cents WHERE state = 'ACTIVE')
  == bounty_escrow projected balance
```

Per-target agreement and per-payout agreement are checked too. This runs inside
`MoneyIntegrityChecker` at every startup and every reconciliation, so a divergence fails the
ledger closed rather than being discovered later.

Database triggers enforce the same invariants independently of the Java code: a
contribution or payout row cannot be inserted without exact posted ledger proof (correct
reason code, exactly two ledger entries, exact accounts, exact signed amounts), a payout
must clear its exact aggregate version and settle exactly the contributions it names,
aggregates may only advance by one version, and contributions and payouts are append-only.

Every add and payout carries an immutable operation UUID and a stable Money transaction ID
derived deterministically from the operation's own identity — a payout from
`(target, aggregate version, recipient, cause)`. A retry therefore reproduces the same IDs
and resolves through ledger idempotency instead of creating a second debit or payout.
`UNIQUE(target_uuid, claimed_version)` on `bounty_payouts` plus the optimistic
`WHERE version = ? AND total_cents = ?` aggregate clear make a double payout structurally
impossible. Concurrency is serialised on the single Money database thread: an add committed
before a payout is included in it, and an add committed after becomes the start of the next
bounty.

`COMMIT_OUTCOME_UNKNOWN` is never treated as success and is never auto-retried under a new
ID. A placement whose outcome is unknown is remembered per contributor, so an identical
retry reuses the same operation UUID and recovers that operation rather than charging twice.
Anything other than `APPLIED`/`ALREADY_APPLIED` fails closed, and an unsettled payout is
always logged. Bounties refuse to operate unless Money routing is exactly safe and the
service state is `READY`. Shutdown stops Bounty first so accepted work drains before
Money and JDBC close.

### GUI, search and input

A 54-slot chest GUI titled `Bounties [%page%/%pages%]`. Slots 0–44 hold bounty player heads;
the bottom row holds Filter (46), Search (47), Previous (48), Refresh (49), Next (50) and
Add Bounty (52) by default, with an optional filler. Every control slot is configurable and
validated as unique within 45–53. Previous and Next always render and are simply inert when
unavailable.

Head lore is deliberately minimal — the plain player name plus one `Bounty: $100K` line, in
compact formatting consistent with Auction and Worth. No UUIDs, contributor counts or debug
data. Skins use only already-available local profiles; rendering never blocks on a network
lookup and a missing skin shows a plain head with the configured name and lore.

Filter cycles Highest Bounty → Lowest Bounty → Recently Added → By Name, defaulting to
Highest Bounty, using the same selected/unselected bullet style as Auction and Worth. Search
is case-insensitive by player name: left click opens the adaptive search input, right click
clears the query and returns to page 1. Clicking a bounty head opens the Add Bounty flow
with that target pre-filled — bound by UUID, not by the mutable display name — and is
configurable via `head-opens-add-flow`.

The Add Bounty flow adapts to the client: a modern Java client gets a native dialog carrying
both Player and Amount plus Cancel/Confirm; Bedrock gets an equivalent custom form; a legacy
Java client collects the two fields sequentially through sign or anvil input and then
confirms in a chest GUI, because no native dialog confirmation exists there. Anvil is always
the final fallback. Input sessions are bound to one actor, carry a random nonce, are
consumed on first claim and expire on a deadline checked independently of their scheduled
task, so a replayed callback does nothing. **No Money moves until the final confirmation.**
Cancelling returns to the exact previous query, sort and page.

Rendering, searching, sorting and pagination run entirely against a bounded immutable RAM
read model rebuilt from SQLite at startup and updated only after authoritative committed
operations. No JDBC or YAML is touched during rendering, there is no per-tick polling and no
per-viewer task. The index reports whether it lists every active bounty; when it does not —
because it is capped, freshly created, or a rebuild failed — settlement consults storage
directly rather than trusting a lookup miss, so a bounty outside the index is still paid.

### Configuration

Everything player-facing and every product policy lives in `bounties.yml`: enabled,
permissions, all messages with per-message `ACTION_BAR`/`CHAT`/`DISABLED` delivery,
broadcast and notification toggles, limits (minimum and maximum contribution, maximum
aggregate, maximum indexed bounties, query length), self-claim, alt-claim and no-killer
policies, the last-attacker window, direct/projectile/indirect attribution switches, GUI
title, every control slot, filler, every button material/name/lore, default sort,
selected/unselected markers, currency symbol, search-none text, input provider routing and
timeout, all dialog/form/sign/anvil titles and labels, and the player-head fallback
presentation. Open, navigation, next-page, previous-page, select, filter,
refresh, search, confirmation, cancellation, success, failure and payout cues
each have independent `enabled`, `sound`, `volume` and `pitch` settings;
opening the browser is silent by default. The split page/select/filter/refresh
cues fall back to `navigate` when absent. Migrating a version-1 file to version
2 adds the missing sound cues, including the two page-direction cues, once;
later owner deletions are preserved. Inert page
arrows never play a cue.

Text goes through the central `ConfigText` parser: MiniMessage, `&` colours and `&#RRGGBB`
are all supported. Dynamic values such as `%player%` and `%query%` are inserted as literal
Components after the owner template is parsed, so a player name can never inject formatting
or a click action.

Configuration validation fails closed: an invalid financial or layout value leaves Bounties
disabled and logs the reason without taking Money, Auction, Sell or the rest of ShotzokCore
down. `limits.maximum-aggregate` is additionally cross-validated against the Money
`maximum-transaction` and `maximum-balance` ceilings, so an owner cannot configure a bounty
that could be funded but never paid out. Migration is additive and one-time, backs the file
up first, never restores an entry the owner deliberately removed, and never overwrites
customised owner text or layout.

### Permissions

- `shotzokcore.bounty.use` — open the Bounties GUI. Default `true`.
- `shotzokcore.bounty.add` — place a bounty. Default `true`.

No raw SQL or unsafe repair command is exposed.

### Known bounded limits

- `limits.maximum-indexed-bounties` (default 500) bounds the RAM read model, not storage.
  Beyond it the browser shows the largest bounties; every bounty is still stored and every
  death is still settled against storage.
- `policy.allow-alt-claims` is a switch with no account-linking source wired, by
  design. Alternate accounts may always claim; setting it `false` has nothing to deny.
- Attribution covers direct, projectile and the common indirect sources (TNT, lingering
  clouds, tamed pets). Exotic indirect chains may resolve to no attacker, which pays the
  victim under the shipped policy.
- A settlement whose durable outcome is unknown is logged and left in escrow; it resolves
  when the identical settlement is retried.

### Verification evidence

- Focused Bounty tests cover compact Money parsing and malformed/overflow/
  precision rejection, player-name resolution, online/offline/self targets,
  insufficient balance, configured minimum/maximum/aggregate limits, stacking
  contributions, duplicate adds, exact escrow backing, exact no-tax payout,
  killer/projectile/void/expired-window/environmental/self/killer-equals-victim/
  alt payouts, no-bounty-no-transaction, duplicate and retried payouts,
  rejected payouts not freezing a bounty, concurrent add versus payout,
  unknown-commit recovery, restart persistence and index rebuild, absence of
  Sell/Auction/Challenge/Keys side effects, GUI slot validation, simple head
  lore, sort, search, query clear, pagination, always-present-but-inert
  arrows, adaptive dialog/form/sign/anvil routing, cancellation restoring exact
  context, literal placeholder injection safety, config validation and
  owner-safe migration, and clean shutdown ordering.
- A local Purpur 1.21.11 acceptance run upgraded an existing Money database
  from schema 5 to 6, rebuilt the bounty index, exercised `/bounty`,
  `/bounties`, `/bountis` and `/bounty add` routing, restarted without replay,
  and shut down cleanly. Existing Money balances and ExcellentEconomy Keys data
  were unchanged, and bounty liabilities, contribution backing and escrow all
  reconciled exactly.

## Discord Bot

The optional embedded Discord bot starts with ShotzokCore. Its startup-only
`discord.yml` installs only when absent and defaults to disabled. Set `token` in
the server's private YAML; a nonempty value takes priority over the optional
environment fallback (`SHOTSURVIVAL_DISCORD_TOKEN` by default). Token changes
require a restart. Server shutdown also disconnects the bot.

Minecraft `/discord link` gives a clickable, copyable five-letter code. Discord
`/link code:ABCDE` completes linking immediately, including while Minecraft is
offline. Codes are case-insensitive, single-use and expire; issuing a new code
invalidates the previous one. Durable limits allow one redemption attempt per
Discord account per minute and 30 total per rolling minute. `/discord unlink`
shows a short clickable confirmation, bound to the player for 60 seconds, then
applies a cooldown. Its internal token is not printed in the default message.
The existing invite and links reload stay
available through `/discord` and `/discord reload`.

Discord supports public profiles, balance, Keys, server status, online players,
leaderboards, events and help, plus private own reports and staff case review.
`/auction [search]` lists public offers through the existing Auction House search
index, with fresh state/revision/expiry/item checks per page and no purchase
actions. Its default embed shows five offers per page, with separate item fields,
bold prices, seller/compact time, and a descriptive empty state. The layout and
auction-specific page size live in `discord.yml`; existing owner files keep their
old layout unless explicitly updated. `/staff` is an ephemeral reports/bugs/dupes dashboard with category,
open-case and navigation buttons; each read revalidates role and native permission.
`staff-role-ids` accepts multiple owner-configured Discord staff roles.
There is no Discord challenges command. Money and Keys retain their existing
currency sources and are public. Vanish is respected in online state/counts;
offline profile stats are read on a worker and profile values cache for 30 seconds.

`/watch` stores up to three Auction House searches per linked Discord account.
Bounded sync scans fresh public listing pages and privately sends small digests
for new matches; the durable cursor moves only after a successful DM. `/notifications`
controls watch, event and own-case status DMs. Event alerts are opt-in and fire
on joining/ready/live transitions; case updates default on and omit staff notes.
An unlinked account receives no DMs. Context-menu **Report message** saves a
Discord message report in the existing local report store, including message IDs
and a short snapshot. It joins `/staff`, `/case` and `/myreports` without assuming
the Discord author is a Minecraft player. Linked reporters, cooldown and duplicate
checks apply. Staff review stays unchanged; reports do not auto-moderate Discord.
New startup-only `discord.yml` feature toggles and copy have code defaults for
older owner files, which are never rewritten.

Optional `role-sync` maps effective LuckPerms permissions to Discord roles for
linked players, including offline Minecraft accounts. The default Survival+
mapping is an inactive example until configured. Temporary ranks expire through
LuckPerms; subsequent passes remove the Discord role. A serialized pass normally
starts every 60 seconds, with early requests on link/unlink and retries after
outages. Roles use individual add/remove endpoints, preserve unrelated roles and
record grant intent durably before the request. Unlink and removed mappings clean
up tracked roles across restarts while sync remains enabled. Missing LuckPerms
retains existing roles until a valid check; disabling sync pauses all changes.
The bot requires Manage Roles and a higher role than its mapped roles.

Button and page tokens are capped at 2048 live tokens globally and 32 per
Discord actor; an actor at the cap retires their own oldest token, so a few
accounts paging quickly cannot exhaust staff pages.

Reports, bugs and dupe cases can use bot embeds with revision-checked buttons.
Each staff action checks guild/role membership, account linking and LuckPerms.
Financial cash actions retain durable resolution and explicit confirmation.
Report writes now use atomic replacement with monotonic revisions. Both game and
Discord interfaces use the same case records. Failed delivery never rolls back
a submission. Saved message IDs support editing cases in place; creation remains
at least once after a crash. Configured bot channels replace their webhook even
during outages, while empty channels preserve webhook delivery.

Presence follows the existing maintenance module. `/discord bot restarting`
announces a planned restart; `/discord bot normal` clears it and
`/discord bot status` inspects connectivity. These require
`shotzokcore.discord.admin` (default op) and do not restart Minecraft.
`/discord link` and `/discord unlink` require `shotzokcore.discord.link`
(default true).
`channels.status` supports public text and announcement channels. It posts a new
embed on ready/maintenance-off (green), maintenance-on (blue), restart (yellow),
and normal shutdown (red). Maintenance changes notify it immediately; player
counts do not trigger announcements. Titles, descriptions, layout and colours
are configured through `status` and `embeds.status`. A bounded in-memory queue
retries failed events independently of staff cases. Shutdown prioritizes the
final state and waits up to three seconds before disconnecting. Panel restarts
that only send `stop` need the restart marker first; forced kills cannot announce.
`channels.reviews` (code default `""`, not in the shipped `discord.yml`) posts
player reviews of the update book (see Update Book). Like `status` it may be a
public channel. Each saved, not yet posted review becomes one embed: title with
the edition, the review text, player and star-rating fields, the player's head
and a colour per rating; every player value is escaped and mentions are
disabled. The shared escaping (`DiscordRenderer.literal`, used for every
player or owner value in every bot embed and message) also defangs bare URLs
(a zero-width space after the scheme colon) and Discord invite hosts
(`discord.gg`, `discord.com/invite`, ...) so neither is clickable, and escapes
line-start block markdown (`#` headings, `-#` subtext, `-`/`+`/`1.` lists;
`>` quotes were already replaced). At most 10 reviews are posted per sync, oldest first, each marked
delivered locally only after Discord confirmed it; failures retry on the next
sync. The bot's delivery record (`review:<id>`) keeps a retry from posting
twice. Empty: reviews stay local and `/whatsnew reviews` shows them; setting
the channel later posts the backlog.
`channels.analytics` (code default `""`, not in the shipped `discord.yml`)
receives the automatic daily and weekly staff analytics reports (see
Analytics). Unlike `status` and `reviews` it is a staff channel: the same guard
as for cases refuses to post when `@everyone` can view it, and the report stays
due until the channel is private. `/analytics [period] [player]` is an
ephemeral staff command with exactly the `/staff` authorization (configured
staff role, linked Minecraft account, and the LuckPerms permission
`shotzokcore.analytics.view`, all rechecked per use) and the shared
interaction cooldown. Its description, option and embed texts live in
`analytics.yml`; errors reuse the `messages` of `discord.yml`. The command is
registered only while analytics is enabled.
See [Discord setup, storage, commands and operating limits](DISCORD.md).

## Reports And Bugs

Players submit reports with `/report` and bugs with `/bug`. Supported clients receive a Paper dialog; older clients use the configured category chest GUI.

Report target fields share `PlayerNames.MAX_LENGTH` with TPA and accept the
complete valid Bedrock name including its Floodgate prefix.

Targets are resolved only from names this server already knows: the input must
pass `PlayerNames.valid`, then an online exact match or
`getOfflinePlayerIfCached` is used. `getOfflinePlayer(String)` is never called,
because for an unknown name it performs a blocking Mojang lookup on the main
thread. The submission cooldown is checked before any lookup.

Submission behavior:

- player reports require a valid target and cannot target the reporter
- bug reports do not require a player target
- details, evidence length, minimum detail length, cooldown, and duplicate window are configurable
- evidence must be a valid `http` or `https` URL when supplied
- a bug command can begin empty because the dialog/fallback collects the actual content
- the reporter's world and block coordinates are saved with the submission
- every successful submission receives a human-readable unique ID
- local persistence succeeds before a webhook is attempted
- a failed webhook never deletes or rolls back the local submission

Default protection uses a 60-second submission cooldown and rejects an equivalent reporter/type/target/category combination for 300 seconds.

Local files are stored under:

```text
plugins/ShotzokCore/data/reports/<submission-id>.yml
```

Staff with `shotzokcore.reports.staff` can open `/reports`, assign an entry, cycle its status, and add notes. Supported statuses are `OPEN`, `INVESTIGATING`, `RESOLVED`, and `REJECTED`. Staff with `shotzokcore.reports.notify` receive an in-game notification when a new entry arrives.

Player-supplied text (details, evidence, reporter and target names, Discord author
names, the free-text assignee, and a mistyped target echoed back to the player) is
made inert before it is substituted into the legacy `&` templates: every `&` is
followed by a zero-width space and `§` is removed. A report cannot obfuscate or
recolour the staff GUI with `&k` or colour codes. Owner config values (category
names, the Discord target prefix and channel label) keep their formatting.

The detail view's buttons read optional `reports.yml` keys with code defaults equal
to the previous hardcoded text; none are shipped, so add them to the live file to
change the wording (`%id%`, `%assigned%`, `%status%`, `%note_count%` and the other
entry placeholders work). An absent lore uses the default; an explicit `[]` shows none.

| Key | Code default |
| --- | --- |
| `staff-gui.detail.title` | `&8%id%` |
| `staff-gui.detail.assign.name` / `.lore` | `&eAssign to me` / `&7Current: &f%assigned%`, ``, `&eClick to assign.` |
| `staff-gui.detail.status.name` / `.lore` | `&eStatus: &f%status%` / `&7Click to change.` |
| `staff-gui.detail.notes.name` / `.lore` | `&eStaff Notes` / `&7Notes: &f%note_count%`, ``, `&7/reports note %id% <note>` |
| `staff-gui.detail.back.name` / `.lore` | `&eBack` / none |

A malformed ID typed into `/reports status|note|assign` is reported as not
found instead of throwing. Each list slot is bound to the report it displayed,
so a report arriving between render and click cannot redirect the click. The
Discord duplicate/cooldown scan uses its own lock and no longer holds the store
lock that main-thread saves and updates wait on.

### Discord webhooks

Report and bug webhooks are configured independently. Environment variables are preferred:

```text
SHOTSURVIVAL_REPORT_WEBHOOK
SHOTSURVIVAL_BUG_WEBHOOK
```

`reports.yml` also supports a `url` fallback, but secrets should not be committed. Only HTTPS webhook URLs are accepted. The payload includes the type, ID, category, reporter, optional target, location, details, and optional evidence.

Mentions are disabled through `allowed_mentions` (and `@` is followed by a zero-width
space). Player text is also Markdown-escaped: `\ * _ ~ | [ ] ( )` everywhere and
`> # -` at the start of a line, so a report cannot render a masked link
(`[safe](https://evil)`), emphasis, spoilers, strikethrough, or a heading, quote or
subtext line. A single-token `http(s)` evidence URL is sent as an `<url>` autolink
instead, because backslashes would corrupt the link; anything inside the angle
brackets is part of the link and cannot render as Markdown.

Permissions:

- `shotzokcore.report.use`
- `shotzokcore.bug.use`
- `shotzokcore.reports.staff`
- `shotzokcore.reports.notify`

## Profile

`/profile` shows player info (layout in `profile.yml`):

- player head and name
- exact/compact internal Money balance
- ExcellentEconomy Keys balance
- playtime
- server stats
- cosmetics (active tag color and suffix/tag)

The legacy Level item is still defined in `profile.yml` but is not placed in
any shipped slot.

Use `/profile <player>` with permission:

```text
shotzokcore.profile.others
```

## Rules

`/rules` uses a category-style GUI when `categories:` exists in `rules.yml`.

Default categories:

- Server Rules
- Agreement
- Chat Rules

Old `rules:` list remains as fallback.

Long rule lore wraps automatically when `gui.wrap-lore` is enabled. Default wrap width is `42` visible characters, controlled by `gui.wrap-width`.

## Update Book (What's New)

Config:

```text
plugins/ShotzokCore/update-book.yml
```

A written book with the latest update notes that opens by itself when a player
joins, so nobody misses what changed on update day. It ships with
`enabled: false`; nothing pops up until the owner has written the notes.

To publish an update:

1. Write the notes under `book.pages`. A page is one string or a list of lines
   (`""` is a blank line). Up to 100 pages; about 14 short lines fit on a page
   and a page does not scroll. Book paper is light, so use dark colours
   (`&0`, `&1`, `&2`, `&4`, `&5`, `&8`). Each line may be ampersand or full
   MiniMessage, including click and hover.
2. Set `edition` to a new quoted id, for example `"2026-09-27"`.
3. Set `enabled: true`.
4. Run `/whatsnew reload`, then `/whatsnew preview` to check it.

Behaviour:

- On join, after `delay-ticks` (default `40`), the book opens if the feature is
  enabled, inside the optional `schedule` window, and the player has not yet
  been shown this `edition`. `show-mode: EVERY_JOIN` ignores the read state.
- The decision is made again when the delay ends: a player who left, entered
  an event, or read it through `/whatsnew` in the meantime gets nothing extra.
  A player with a menu open (or on the death screen) is retried every 3
  seconds for up to 30 seconds instead of having the menu closed.
- The edition is recorded as read only after the book, or its Bedrock chat
  fallback, was actually delivered. Changing `edition` shows it to everyone
  again.
- Brand-new players (`show-to-first-join: false`, the default) skip the book
  on their first join and the edition counts as read for them: update notes
  are not news to someone who has never played. In `EVERY_JOIN` mode nothing
  is recorded for them.
- A player who joins inside a managed event world, or whose inventory is still
  owned by an event, is skipped for that join without being marked read, so the
  next ordinary join shows it.
- `schedule.active-from` / `active-until` accept `"2026-09-27"` or
  `"2026-09-27T18:00"` in `schedule.timezone` (default `Europe/Brussels`), or an
  explicit offset. A date-only end includes that whole day. `""` means no limit.
  The window only limits the automatic join popup; `/whatsnew` works any time
  while `enabled` is true.
- `/whatsnew` reopens the current book and also marks it read. `/whatsnew
  preview` (admin) ignores `enabled`, the window and read state and never
  marks anything read.

Bedrock: Floodgate/Geyser players and the configured Bedrock name prefixes
(the shared rule behind `ShotzokCorePlugin.isBedrockClient`, the same one
Settings uses for dialogs) receive the book as chat lines when
`bedrock.fallback` is `CHAT` (the default): `bedrock.header`, then every page
line with `bedrock.page-separator` between pages, then `bedrock.footer`. A
non-empty `bedrock.lines` replaces the pages with a shorter chat summary.
`BOOK` opens the book screen for them too. If the book screen ever throws for
a Java player, the chat form is sent instead and logged.

Validation (`/whatsnew reload` keeps the last good book on any of these):
`edition` 1-64 letters, digits, `.`, `-` or `_`; `delay-ticks` `0-1200`; at
most 100 pages, 1024 visible and 8192 configured characters per page; title at
most 32 visible characters (the vanilla limit), author 64; at least one page
while enabled; quoted dates and a known time zone; `active-from` before
`active-until`; at most 100 Bedrock lines. If the file is invalid at startup the
update book alone stays off (the rest of ShotzokCore starts normally) until a
`/whatsnew reload` succeeds.

Storage: `data/update-book-seen.yml` holds one entry per player UUID - the last
edition shown. It is read once at startup and cached; changes are written in
the background through the atomic config writer, coalesced, and flushed at
shutdown. An unreadable file is logged and never overwritten. Delete a
player's entry to show them the current edition again.

### Reviews

Players can review the current edition with `/whatsnew review` or the
`[Write a review]` link on the last page of the shipped book (owners who
already wrote their own pages add that line themselves:
`<click:run_command:'/whatsnew review'>...</click>`).

- Input: players the shared client-support rule allows
  (`ShotzokCorePlugin.shouldUseDialog`) get a Paper dialog with a multi-line
  text box and, when `reviews.ask-rating` is true, a 1-5 star slider. Everyone
  else - Bedrock, older clients, dialogs switched off, or a dialog that fails to
  open - gets a chat prompt: the next chat line is the review, `cancel` aborts,
  and it expires after `reviews.chat-timeout-seconds` (default 120). In chat a
  rating is optional: a line starting with `1:` to `5:` (`4: great update`)
  carries that rating, anything else is unrated. A chat line holds at most 256
  characters, so the chat prompt's `%max%` shows `min(max-length, 256)`.
- Chat prompt convention: it listens at `LOW`, after the Admin Panel key prompt
  at `LOWEST`. A line another prompt already cancelled is never taken as a
  review; the review prompt is dropped instead. The line it takes is cancelled,
  so a review never appears in public chat. One pending prompt per player; a new
  one replaces it, and quitting clears it.
- Rules: `reviews.enabled`, and with `require-book-enabled: true` (default) only
  while the book itself is `enabled`; permission `shotzokcore.whatsnew.review`;
  `max-per-edition` (default 1) per player per edition; `cooldown-seconds`
  (default 60, in memory); `min-length` 10 / `max-length` 500 characters (code
  points) after cleaning. Cleaning strips colour codes, control characters and
  bidirectional overrides and collapses blank lines. A review started for one
  edition is refused if the owner changes `edition` before it is submitted.
  Too short or too long reopens the dialog with the text, or re-arms the chat
  prompt.
- Moderation (none of these keys are in the shipped file; code defaults apply):
  `reviews.block-links` (default `true`) refuses URLs, `www.` hosts, Discord
  invites and bare `.com/.net/.org/.gg/.io/.xyz/.ru` domains;
  `reviews.blocked-words` (default empty list) refuses whole-word,
  case-insensitive matches; both reopen the dialog or re-arm the chat prompt
  with `messages.review-blocked-link` / `review-blocked-word`.
  `reviews.block-muted` (default `true`) asks LiteBans, through the Mod Panel's
  bridge, whether the player is muted, when `/whatsnew review` starts and again
  at submit; a muted player gets `messages.review-muted`. Without LiteBans, or
  when the lookup is busy or times out, the mute check is skipped (the link and
  word filters still apply). All three messages have code defaults.
- Storage first: each review is one file,
  `data/update-reviews/<id>.yml` (id like `UR-20260927-3FA2C1`, player UUID and
  name, edition, rating 0-5 with 0 = none, text, `created-at`,
  `discord.delivered`, `discord.message-id`), written on a background thread
  through the atomic config writer (fsync, then rename). Only after it is on
  disk does the player get the thank-you message and does the review become
  visible to the Discord bot. A failed write tells the player and keeps
  nothing. The directory is read once at startup and cached; limits, the staff
  list and the Discord sync only read the cache. Unreadable files are logged and
  left untouched. The store loads even when `update-book.yml` is invalid, so
  saved reviews stay deliverable.
- Discord: `discord.yml channels.reviews` (see Discord Bot). All embed texts
  live here under `reviews.discord` (title, labels, footer, `avatar-url` template
  with `%uuid%`/`%player%` or `""`, and `colours.no-rating` /
  `colours.rating-1..5`). Optional, with code defaults: `rating-format`
  (`"%stars% (%rating%/5)"`) and `fallback-title` (`"Update review"`, used if
  the title renders empty).
- Staff: `/whatsnew reviews [page]` lists every review newest first
  (`list-page-size`, default 8): delivery mark, name, stars, edition and the
  first 60 characters. Optional marks with code defaults:
  `reviews.list.delivered-mark` (`✔`), `pending-mark` (`…`) and `no-rating`
  (`-`).

Commands:

- `/whatsnew`, `/updates`, `/changelog`
- `/whatsnew review`
- `/whatsnew preview`
- `/whatsnew reload`
- `/whatsnew reviews [page]`

Permissions:

- `shotzokcore.whatsnew.use` (default: everyone)
- `shotzokcore.whatsnew.review` (default: everyone) - write a review
- `shotzokcore.whatsnew.admin` (default: op) - preview, reload and the review list

Not covered by tests: how the book looks in the client (line wrapping, colours
on the page) and how Geyser renders it, the review dialog's look, the Geyser
chat flow and the real Discord embed. Check the book with `/whatsnew preview`
and try `/whatsnew review` on a Java and a Bedrock client before enabling.

## Analytics

Staff-only server statistics, recorded by ShotzokCore and read with
`/analytics` in game or reported by the Discord bot. Nothing is shown to
players. Package `com.shotzok.analytics`; config `analytics.yml` (shipped
`enabled: true`, protected root `feature-usage.features`, reload
`/analytics reload`; `enabled` itself needs a restart).

### What is recorded

- **Sessions**: player UUID, join and quit time, how the session ended
  (`QUIT`, `SHUTDOWN`, `RECOVERED`, `REJOIN`). Per player the last known name,
  first and last seen, and whether the first join was a genuinely new player
  (`!hasPlayedBefore()` at join, so players from before analytics existed are
  not counted as new).
- **Online counts**: sampled once a minute on the main thread (vanished staff
  excluded while `collection.exclude-vanished-from-online` is true) and stored
  only as hourly sample count, sum and peak (UTC hours).
- **Feature use**: `PlayerCommandPreprocessEvent` at `MONITOR` with
  `ignoreCancelled = false`; a cancelled command is explicitly skipped and not
  stored at all, because a command CommandWhitelist, a freeze or an event
  restriction blocked was attempted, not used. The root (lowercase, slash and
  `plugin:` namespace removed) is mapped to a feature through
  `feature-usage.features` (aliases such as `ah`/`auction`, `tpa`/`tpahere`).
  Legacy counts are kept in memory per hour and feature and written with the
  minute tick. Detailed interest separately stores UUID, action key and time,
  never arguments. A command can still fail its own validation and is not a
  completed action.
- **Money supply**: once per local day, the first time the server runs that
  day, the sum of all player balances is copied from Money into
  `analytics_money_daily`.
- **A heartbeat** with every minute tick, and once when the store opens.

Privacy: no IP address, chat line, command argument, location or disconnect
message is stored. Admin-entered event/update marker labels are deliberately
stored. Raw sessions, detailed actions and minute samples are deleted after
`retention.sessions-days` (default 90, minimum 60 so 30-day deltas work);
hourly counts, daily Money supply and first/last-seen rows after
`retention.aggregates-days` (default 365), which must be at least
`retention.sessions-days` (a smaller value is a validation error: the player
rows would be pruned before the sessions that reference them). A player row
with an open session is never pruned. Pruning runs at startup and once per local day.

### Storage and threads

`data/analytics/analytics.db` is its own SQLite database (application id
`SANL`, `user_version` = schema version, currently 3, STRICT tables) in WAL
mode with `synchronous=NORMAL`: it is statistics, not money. A newer or
foreign database is refused and left untouched; a future schema upgrade first
writes a verified online backup to `data/analytics/backups/` (newest three
kept). One connection and one worker thread (`shotzok-analytics`) with a
bounded queue (4096) do every read and write in order. The main thread only
offers small events and never waits; a full queue drops the event with a
rate-limited warning (minute-tick feature counts are kept and retried). If
the database cannot open, analytics logs one error and stays off; nothing else
depends on it. On disable the pending counts are flushed, every open session
is closed at that moment and the store drains for up to five seconds. The
connection is closed once the worker has stopped even when the close task
could not be queued (full queue) or was discarded after the timeout.

Crash handling: a session still open at startup was not closed by a quit or a
clean shutdown, so it is closed at the last heartbeat (at most one minute of
playtime is lost, none is invented). A session that joined at or after that
heartbeat has no measurable length: it is stored as `RECOVERED` with quit equal
to join, still counts as played (unique players, sessions started), but is left
out of every length statistic (average, median, buckets, bounce rate, and the
player lookup's average) instead of counting as a 0 ms bounce. Opening the
store writes a heartbeat, so this applies to sessions from the moment the
server started. Players already online when analytics
starts get a session from that moment.

### Metrics

For a period `[start, end)` and the equal period before it (deltas ▲/▼ as a
whole percentage, `new` when the previous period was zero):

- **Players**: unique players with a session overlapping the period, sessions
  started, new players (first join in the period), total playtime (overlap of
  every session with the period; an open session counts to now) and playtime
  per unique player.
- **Retention**: D1/D7 = of the new players whose first day was 1 (or 7) days
  before a day in the period, how many *joined* again on that day (a first
  session running past midnight does not count as coming back). Days are
  calendar days in `timezone`.
- **Online**: peak (and its hour) and average from the minute samples; hours
  without samples (server offline) are not averaged in. Single-day periods get
  a 24-character sparkline (`format.sparkline`, `·` for hours without data;
  23/25 characters on DST days).
- **Session length**: sessions that *started* in the period and have *ended*
  are measured from join to quit; a player still online is left out until they
  quit (so a report never shows a just-joined player as a bounce), a
  crash-recovered session ends at its heartbeat, and a recovered session of
  unknown length (see Crash handling) is left out. Average, median (mean of the
  two middle values for an even count), a distribution over
  `sessions.bucket-edges-minutes` (default `<1m, 1m-5m, 5m-15m, 15m-1h,
  1h-3h, >3h`; an edge value belongs to the bucket above) and the bounce rate:
  the share shorter than `sessions.bounce-seconds` (default 120, strict less
  than). The bounce rate is also shown for new players' first-ever session
  (the session that started exactly at their first-seen time).
- **Legacy economy summary** (read-only, see below): player bank balances and
  their change over the period (daily snapshots at both ends, or the live value
  when the period ends now). Historical reports use the ending snapshot, not
  today's balance. Also Sell payouts, Auction House sales volume and count, bank tax and
  `/pay` tax burned, `/pay` transfer volume (what recipients received) and
  count, top sellers by Sell payout (names from the last known name).
- **Features**: top `reports.top-features` features by uses with deltas.
- **Reviews**: the current update-book edition (or the newest reviewed one):
  review count, rated count, average stars, 5-to-1 star distribution and
  reviews written in the period, read from the review cache.

### Economy queries

`MoneyAnalyticsService` (implemented by `SQLiteMoneyService`, exposed as
`ShotzokMoneyModule.analytics()`) supplies SELECT-only queries that run as
operator reads on the Money worker through its single connection: the sum of
player balances from `money_balance_projection`, and credits per reason from
POSTED ledger entries decided in the window (`SELL`, `AUCTION_SETTLEMENT`,
`BANK_TAX` into `bank_tax_sink`, `TAXED_PLAYER_TRANSFER` tax into
`payment_tax_sink`, `PLAYER_TRANSFER`/`TAXED_PLAYER_TRANSFER` player credits)
plus the top sellers. Analytics never opens `money.db` and never writes to it.
When Money is not READY or a query takes more than 10 seconds, only the
economy values show `format.unavailable`.

### Reports and commands

Periods: `today`, `yesterday`, `7d` (the last six days plus today) and `30d`
end now and compare with the same elapsed time the same number of days
earlier; the daily report covers the previous calendar day, the weekly report
the 7 days before the configured weekday. `ReportSchedule` only considers the
most recent scheduled time of each report: it is sent when it passed less than
`reports.catch-up-hours` ago (default 12, at least 5 minutes), its period key
(`daily:2026-09-24`, `weekly:2026-09-21`) is not yet recorded in
`analytics_reports`, and analytics was already collecting before the period
ended. A report is recorded as sent only after Discord confirmed the post;
the bot's delivery record `analytics:<key>` stops a retry from posting twice.
So restarts neither resend nor skip, an offline 09:00 is caught up once, and a
report missed by more than the window is skipped. Times inside a DST gap move
forward; a doubled time fires once.

`/analytics [today|yesterday|7d|30d] [page]` opens the staff chest dashboard
(default 7d/overview). `/analytics chat [period]` prints the preserved
`chat.lines`; `dashboard.enabled: false` makes ordinary `/analytics` use that
summary too. Console prints the chosen dashboard page.
`/analytics player <name>` prints `player-lookup.chat-lines`. Both have a
per-player cooldown (`command-cooldown-seconds`) and one lookup in flight per
sender. The Discord `/analytics` command shows a private dashboard with
actor-bound page/period/refresh buttons, or
with `player:` the player lookup. Embed titles, fields, colours and list lines
are templates in `analytics.yml`; every value is escaped once through the
Discord renderer, mentions are disabled, and the renderer keeps Discord's
limits (256/1024 characters, 25 fields, 6000 total). If a title renders empty,
the optional `discord.titles.fallback` (code default `Analytics`) or
`discord.titles.player-fallback` (`Player analytics`) is used. A field whose
placeholders are all empty is left out (the hourly chart of a weekly report,
reviews without an edition).
Automatic daily and weekly embeds retain the original summary, including
`Most used features` (mapped command counts), then append configurable
`dashboard.report-fields` for completed gameplay, durable economy outcomes,
menu openings and command interest, and server health/data coverage. Detailed
outcome and health fields appear only when the report has detailed insights;
unavailable values stay `n/a`. The bundled fields are defaults for existing
owner files and `/analytics reload` picks up changes; an explicit `[]` hides
all extra fields. Command interest records an accepted command, which can still
fail its own validation, while completed outcomes use their own recorded events.

Player lookup: the name must pass `PlayerNames.valid`; the server's cached
name lookup is tried first (never a Mojang request), then the last known name
in `analytics_players` (case-insensitive, most recently seen). It shows first
and last seen, kept sessions (and those in the last 7 days), playtime, and the
average and longest ended session. Sessions and playtime cover only the kept
sessions. A vanished player is never shown "online now" to Discord or to staff
without `shotzokcore.analytics.admin` or `shotzokcore.vanish.use`; their
current session is then left out and last seen is their last quit.

### Detailed dashboard

Seven pages: `overview`, `players`, `economy`, `features`, `onboarding`, `health`,
and `updates`. The overview shows headline numbers, the three largest comparable
changes, data coverage and current backed Money. Pages reuse the loaded report;
period changes and Refresh query again. The chest menu supports Java and Bedrock.
Titles, fields, materials, slots, controls and explanations live under
`analytics.yml` `dashboard`. Missing additions use bundled fallback values;
explicit empty field lists remain empty. No config-version bump is needed.
Shared page bodies are plain text; chest tooltips wrap at `dashboard.lore-width`
(56 characters by default) and use `dashboard.texts.lore-line` for GUI styling.
Dynamic player/marker text stays literal rather than becoming colour or markup.
Inventory moves/drags are cancelled, every interaction rechecks permission, and
an asynchronous refresh does not reopen a closed dashboard. Discord button
sessions expire after five minutes and recheck role/link/LuckPerms on every use.

**Successful actions.** Durable Sell counts/unique users come from completed
receipts, listings from activation, purchases from SOLD listings, and payments
from posted player debits. These can include retained history before this
upgrade. Separately observed gameplay outcomes include saved homes, confirmed
home/RTP/TPA teleports and live completed Sell events. Receipt IDs deduplicate
replayed Sell events. Commands and menus have separate action keys, unique users
and repeat users (more than one occurrence in the window). These independent
counts are not a purchase conversion rate. Gameplay detail starts at schema-v2
collection; old actions are not guessed from commands.

**Onboarding.** Exploration teleport, first sale and saved home are independent
first-24-hour milestones. Only genuine new joins in the selected period after
detail collection began, with a full 24 hours observed by the report end, enter
the denominator. Median time uses achievers only; the 24-hour endpoint is
exclusive. Up to eight weekly join cohorts show exact-day D1/D7/D30 return counts
as of the report end. Target days must finish before inclusion in a denominator.
A session spanning midnight is not a rejoin. Low rates suggest investigation,
not a proven reason someone left.

**Activity.** Minute samples contain estimated active/idle counts, staff counts,
new-today/returning counts, mean MSPT and exit counts. Movement/look changes,
interactions, inventory clicks and commands reset inactivity. Idle means no
observed input for `dashboard.idle-seconds` (default 180), not a punishment or
exact measure of attention. Player-minutes are sample counts. Coverage is samples
divided by elapsed minutes, capped at 100%; absent samples are unknown. The UI
shows collection start and dropped events this run. Health includes samples
above `dashboard.lag-mspt` and exits within two minutes of an observed lag sample.
This overlap proves no cause; minute sampling can miss brief spikes.

**Network latency (ping).** MSPT only sees the main thread. Teleports and chunk
sending can push connections to 100-2000 ms while TPS stays 20 and MSPT low, so
each minute sample also reads `Player#getPing()` (the keep-alive round trip) on
the main thread for exactly the players it counts as active/idle: vanished
players follow `collection.exclude-vanished-from-online` and staff follow
`dashboard.exclude-staff`. A ping of 0 or less (not measured yet) or above
60000 ms is not a measurement and is ignored, never averaged in as 0 ms.
`PingSample` stores per minute the players with a valid ping, their mean, the
nearest-rank p95 (the smallest value with at least 95% at or below it; with
few players this is the highest ping), the maximum, how many were at or above
`dashboard.high-ping-ms` (code default 250, 20-60000, not in the shipped file)
and that threshold. A minute whose p95 reached it is a high-ping minute; exits
within two minutes after one are counted like lag exits. Schema 3 adds these as
nullable `analytics_samples` columns (`ping_players`, `ping_mean`, `ping_p95`,
`ping_max`, `ping_high`, `ping_high_ms`, `ping_exits`). Minutes sampled before
the upgrade keep NULL and are unknown, not 0 ms; a tracked minute with nobody
measurable has `ping_players = 0` and no values. The report (`AnalyticsInsights.Ping`
for the period and the previous period) gives measured minutes, the mean ping
over player-minutes, the mean and maximum per-minute p95, high-ping minutes and
exits near high ping out of the exits of tracked minutes. The health page shows
them directly after the MSPT field, in game and on Discord, with the previous
period's p95 and the change. That field comes from code-default texts
`dashboard.texts.ping-field-name`/`ping-field-value` (plus `ping-value`,
`%value% ms`) so existing owner files get it without an edit; it is not added
when the page already uses a `%ping_...%` placeholder, has no `%mspt%` or
`%lag_samples%` field (including an explicitly empty list), has no free content
slot, or `ping-field-name` is blank. Placeholders: `ping_mean`,
`ping_percentile`, `ping_percentile_max`, `ping_percentile_previous`,
`ping_percentile_change`, `ping_mean_previous`, `ping_samples`,
`ping_high_minutes`, `ping_high_minutes_previous`, `ping_exits`,
`ping_exit_total`, `ping_threshold`; unknown values show `format.unavailable`.
Ping is what the server measures for each connection; for Bedrock players that
is the Geyser connection's value, which has not been compared with the client.
Only per-minute aggregates are stored, never a player's ping.

Staff is OP or `dashboard.staff-permission`. `dashboard.exclude-staff` filters
player sessions, actions, cohorts and collected activity; changing it requires
restart. Sessions/actions retain classification at collection, cohorts use
first-observed classification, and old rows default to unclassified/nonstaff.
Detailed minute views use samples collected with the same exclusion setting,
so changing the setting can leave missing history. Legacy hourly online counts
always retain all visible players. Financial totals and durable economy outcomes
include everyone. Vanish online exclusion remains separately configurable.

**Economy.** A timestamped current snapshot separates bank balances, cash backing
and bounty escrow; their sum is total backed Money. Active, frozen and pending
cash are disjoint subsets of backing, not additional money. Authentic serials
count once, including when an item was copied. Auctions settle directly and have
no extra Money escrow balance. Bank median and richest rounded-up 10% share
include all stored player accounts; cash cannot reliably be attributed to its
current holder. Activity-window creation/destruction is computed per posted
operation across player + cash-backing + bounty-escrow accounts, grouped by
reason. Transfers and cash/bounty conversions net to zero. Up to five frequently
traded auction materials show weighted unit price, trade/item counts and previous
period comparison. Different item metadata can share a material, so this is not
an inflation index. All reads use Money's worker/connection without schema writes
or changes to its durability.

**Updates and alerts.** An update-book edition is marked when first observed.
`/analytics mark <label>` (analytics admin) adds an event, outage or manual release
label of at most 80 characters. Updates compares unique players and recorded
gameplay completions in equal elapsed windows before/after a marker, capped at
seven days and available history, alongside current-edition reviews. Startup
has no invented pre-release history; first observation is not a claim about an
earlier deployment time. Milestones and markers follow aggregate retention.

`dashboard.alerts` defaults to checking every 15 minutes through the private
Discord analytics channel. It compares the last 24 hours with the same hours one
week earlier: new-player bounce increase (percentage points), average online
drop or Money creation increase. Minimum sample/session counts, 80% online
coverage on both sides, a usable baseline and sufficient history are required.
Missing data never means recovery. A threshold crossing posts once, recovery
posts once, and cooldown applies before a new incident. State/revisions persist
only after Discord confirms delivery; the bot delivery key deduplicates retries.
No public channel or new webhook is used. Alerts stay quiet until the comparison
baseline exists, and are suppressed after dropped collection events this run.

The `ping` alert is active when the window's mean per-minute p95 ping is at
least `dashboard.alerts.ping-p95-ms` (code default 200, 20-60000) **and** rose by
at least `dashboard.alerts.ping-increase-ms` (code default 75, 1-60000) against
the week-earlier window. Both windows need `minimum-samples` minutes with a
measured ping; no 80% coverage rule applies, because an empty server at night
has no ping to measure. A window without ping data (before schema 3, nobody
online) produces no signal, so it neither raises nor resolves the alert. It
uses the same cooldown, hysteresis and delivery as the others; texts are the
code defaults `dashboard.texts.alert-ping` and `recovery-ping`. None of the ping
keys is in the shipped `analytics.yml`; an owner can add them under `dashboard`
and they are validated like the neighbouring keys (no config-version bump).

## Store, Discord And Website

Config:

```text
plugins/ShotzokCore/links.yml
```

Commands:

- `/store`
- `/discord`
- `/website`

All three send:

- clickable chat link
- actionbar message
- sound effect

Permissions:

- `shotzokcore.links.store`
- `shotzokcore.links.discord`
- `shotzokcore.links.website`
- `shotzokcore.links.reload`

## Broadcasts

Broadcasts are independent from the secured admin panel. Opening `/broadcast` or `/broadcast gui` only shows the broadcast presets and cannot navigate to admin tools.

Commands:

- `/broadcast gui`, `/bcast gui` - open the standalone preset GUI.
- `/broadcast <message>`, `/bcast <message>` - send a custom broadcast directly.
- `/broadcast reload` - reload `broadcast.yml`.

Permissions:

- `shotzokcore.broadcast.use`
- `shotzokcore.broadcast.reload`

Broadcast actions are logged separately under `plugins/ShotzokCore/logs/broadcast.log`. The old `shotzokcore.adminpanel.broadcast` permission remains accepted for migration compatibility, but it no longer requires admin-panel verification.

Typed broadcasts (`/broadcast <message>` and the GUI chat prompt) accept `&`
codes or MiniMessage limited to colours, decorations, gradient, rainbow and
reset (`ConfigText.userFormatted`). Click, hover, insertion, selector, NBT and
other tags stay literal text; plain `http(s)` URLs are still made clickable.
Owner-written presets in `broadcast.yml` keep the full config syntax.

The GUI chat prompt expires after 60 seconds (`messages.input-expired`, code
default "Broadcast input expired."). It listens at `LOW`, after the Admin Panel
key prompt at `LOWEST`; a chat line another prompt already consumed is never
broadcast or logged, and the pending broadcast prompt is cancelled instead. The
Mod Panel search/reason prompt follows the same rule.

## Maintenance

Commands:

- `/maintenance on`
- `/maintenance off`
- `/maintenance reload`

Aliases:

- `/maint`
- `/maintenice`

Maintenance includes MOTD changes and join bypass handling.
Accepted maintenance commands and reloads also refresh Discord status immediately.

Permissions:

- `shotzokcore.maintenance.admin`
- `shotzokcore.maintenance.bypass`

## Mod Panel

### Helper panel

`/helperpanel [player]` uses the same browser and chest-menu style, with
All/Online/Offline filters, pagination, refresh and private chat search. Offline
players require a search; known Bedrock names are supported. Reports & Bugs has
a return button that restores the originating player screen or browser context.
The helper panel lists and opens only players the helper can see
(`Player#canSee`): a vanished staff member is not listed, `/helperpanel <name>`
does not find them, and an already-bound target that becomes unseen is treated
as not found. `/modpanel` keeps its full roster.

The player screen offers account-mute status, permitted LiteBans mute presets
and a separate unmute confirmation. It never offers ban, kick, freeze, inventory
editing or custom reasons, even for operators. `/modpanel` keeps its existing
access rules.

Default entry permission is `shotzokcore.reports.staff`, configurable under
`helper-panel.access-permission` in `mod-panel.yml`. Entry grants no action rights:

- Status requires `litebans.checkmute`.
- Mute requires `litebans.mute` and the imported preset's own permission.
- Unmute requires `litebans.unmute` or `litebans.unmute.own`; LiteBans decides
  whether the staff member can remove that particular mute.
- Reports requires `shotzokcore.reports.staff`.

Confirmations bind to the displayed target and template revision and recheck
permissions, self-action safety and ModPanel exemption. Commands run as the
actual staff player. Native duration caps, cooldowns, ladders, immunity and staff
attribution remain authoritative. Lore shows the **configured preset duration**;
the helper's LiteBans limits may reduce it. Unmute success waits for a matching
LiteBans removal event. Unconfirmed actions are not automatically retried.

Status displays active account mutes across all scopes: reason, staff username,
remaining duration and scope. It excludes IP mutes and never exposes addresses.
Database work runs off the server thread, with at most four concurrent queries
and a ten-second UI timeout. Late results cannot reopen a closed menu, overwrite
another target or reveal data after permission loss. Refresh reads a new snapshot;
status is informational, not authorization.

The protected `helper-panel` block owns titles, slots, lore, buttons and the
reports return item. Labels, messages, sounds, safety and input timeout are shared
with ModPanel. `/modpanel reload` validates both views and closes open panels.
Deleted helper children stay deleted. An absent whole block disables the feature;
add the shipped block once to an older live config. No schema bump is required.

If you use CommandWhitelist, also allow `helperpanel` in the helper group.
Helpers need the default entry permission and the relevant LiteBans rights; no
ModPanel grants are needed. LiteBans duration limits for helpers (for example
`litebans.group.helper`) are LiteBans policy and are not granted by this
feature.

### Moderator panel

Command:

```text
/modpanel
```

Alias:

```text
/mod
```

Used for moderation actions such as player search, freeze, invsee, endersee, LiteBans actions, and configured staff tools.

The player browser supports All, Online, Frozen and Offline filters. Offline
players require a search; ordinary online browsing never enumerates offline
player files. `/modpanel <exact known name>` opens that player's actions directly.
Heads show status, world, ping and freeze state. Back navigation retains the
browser page, query and filter. Kick now requires confirmation. Inventory and
ender-chest inspection retains its existing **editable** behavior, stated in
the button lore. Chat input expires after `input.timeout-seconds` (default 60).
Freeze movement reminders are limited to once per three seconds; the existing
owner-controlled clear-on-quit policy remains unchanged.

Each rendered player/preset/control is bound to its displayed identity and
action, so joins, quits and changing lists cannot redirect a click. Disabled or
permission-hidden buttons have no handler; all inventory movement, drags and
non-left/right gestures are cancelled. Confirmation actions are single-use.
Module reload closes open panels and cancels pending chat input.

### LiteBans presets

LiteBans is an optional Paper dependency, loaded before ShotzokCore. The public
LiteBans API 0.6.1 is compile-only and never bundled; runtime behaviour was
verified against LiteBans 2.18.8, which the server operator must supply. When absent, the other staff tools still
work and punishment selection reports unavailable.

Manual Ban/Mute menus import `ban-templates` and `mute-templates` from the
installed LiteBans data folder's `templates.yml`. That file is read-only and is
never reordered, rewritten, defaults-merged or copied into ShotzokCore. The old
`litebans.ban-reasons` and `mute-reasons` lists remain for owner-file compatibility
but no longer drive the menus. Automatic sign moderation still uses the
configured command templates described below.

The preset menu paginates and displays the configured reason and duration.
Ladders display the configured first-to-last progression, **not** a predicted
next offense; LiteBans determines the actual step. A missing duration is shown
as the LiteBans default. Custom reasons require their existing permission and
explicitly show a permanent punishment before confirmation. They cannot inject
LiteBans command flags. Target UUIDs are sent internally; player-facing UI uses
names. Commands run as the moderator, preserving LiteBans permissions, immunity,
limits, ladder handling and staff attribution. Staff therefore need both the
ShotzokCore action permission and applicable LiteBans permissions (including the
template permission and any ladder-specific checks).

After editing presets, reload **LiteBans first**, wait for its successful reload,
then run `/modpanel reload`. Both systems must have loaded the same file before
using the menu. An open confirmation carries the catalogue fingerprint; a
changed, removed or unreadable file blocks execution until reloaded. Existing
confirmations are closed on a ModPanel reload. Do not edit templates while
moderators are issuing punishments; LiteBans owns the command execution timing.

Success is reported only after a LiteBans API entry matches the target, action,
staff identity and selected preset/reason. Pending actions block duplicate
submissions for the same target/type. A 20-second timeout reports **unconfirmed**
and asks staff to inspect LiteBans history before retrying; it never automatically
reissues the punishment. Command acceptance alone is not proof of application.

Player-edited standing signs, wall signs, hanging signs, front/back sign sides,
and item names typed into physical anvils pass through the `sign-moderation`
policy in `mod-panel.yml`. Virtual plugin anvils are excluded because their
rename field is a search box rather than an item rename. Matching is
case-insensitive and normalizes accents, spacing, common symbol/number
substitutions, and a bounded set of Unicode lookalikes. `TERMS` rules use whole
normalized words or phrases; the built-in `ADVERTISING` detector covers URLs,
domains (including `dot` obfuscation), email addresses, and valid IPv4 server
addresses. Owner allowlisted hosts are not censored.

Obfuscated domains need stronger evidence the more a form resembles ordinary
writing, because a match wipes the sign and issues a console mute:

- `name.tld` with no whitespace: any alphabetic TLD (a plain domain).
- `name[dot]tld` / `name(dot)tld`: any alphabetic TLD.
- `name dot tld`: only a listed TLD (`com net org gg io xyz uk de nl eu ru tk
  cc biz info tv co me club online site store shop host fun pro dev app games
  network`), so `polka dot dress` is not an advert.
- `name . tld` / `name. tld` (a literal dot with whitespace beside it): only TLDs
  that are not everyday words (`com net org gg io xyz uk de nl eu ru tk cc biz
  info tv`). Sentence punctuation such as `Keep out. Thanks`, `Welcome. Enjoy`,
  `Welcome. Be nice` or `Mr. Bob` never matches, while `play . evil . net` and
  `evilmc. gg` still do. The accepted gap: `evil . fun` style spacing with a
  word-like TLD is not caught.

The server's own hosts are allowed automatically: the `links.website.url` and
`links.store.url` hosts from `links.yml` are added to
`advertising-allowed-hosts` whenever `mod-panel.yml` is loaded or reloaded (a
`links.yml` change needs `/modpanel reload`). The Discord link is deliberately
not added, because `discord.gg` is shared by every server's invites.

Anvil names are judged only when the player takes the renamed result (any click
on the result slot, or a double-click collect), not on every keystroke through
`PrepareAnvilEvent`, which punished half-typed prefixes of harmless words.

The shipped explicit `inappropriate-content` term rule blocks configured
sexual/profane item names and sign text, including the common inflections in
`mod-panel.yml`. Normalization also catches spaced or symbol-separated forms;
whole-word boundaries prevent embedded matches such as `Sussex`.
Severe discriminatory terms remain a higher-priority `BAN` rule. Explicit
hate/death-threat phrases and operator-prohibited public-figure references use
separate `MUTE` rules and LiteBans reasons, so policy can be tuned without
weakening or relabelling the racism rule.

If any line matches, every line on the edited sign side is cleared and the
configured `replacement` marker is written to its first line before punishment.
The shipped marker is `[censored]`; an explicitly blank marker leaves the side
fully empty. A matching physical-anvil rename clears its result slot, so the
item cannot be taken with the rejected name (the take is cancelled). If one edit hits multiple rules,
only the enabled rule with the
highest unique priority runs. Its `BAN` or `MUTE` action selects the existing
`litebans.ban-command` or `litebans.mute-command`; `%reason%` receives the
configured LiteBans template name, so `Racism` is equivalent to using that
template through `/ban`, not to checking the punished player's group
permission. Dispatch happens as console on the next server tick after the sign
change has been accepted.

Missing/unavailable LiteBans templates fail closed for automatic sign/name
punishments as well: text stays blocked and a `TEMPLATE_UNAVAILABLE` incident is
logged. The shipped rules name the LiteBans templates `Inappropriate-Content`
and `Prohibited-Reference`; if your LiteBans `templates.yml` does not define
them, those rules block the text but punish nobody. No substitute punishment or
template is invented.

Detection, command acceptance, and command failure are logged with an
incident UUID, player identity, rule, action, template, context, and block
location. Raw sign or item-name text is deliberately excluded from logs and
staff alerts.
Command failure never restores offensive text. A five-second per-player,
per-location, per-rule guard prevents duplicate event delivery from issuing a
second punishment. `TERMS` lists are explicit owner policy; an empty list does
not attempt contextual classification.

Important permissions:

- `shotzokcore.modpanel.use`
- `shotzokcore.modpanel.reload`
- `shotzokcore.modpanel.kick`
- `shotzokcore.modpanel.freeze`
- `shotzokcore.modpanel.invsee`
- `shotzokcore.modpanel.endersee`
- `shotzokcore.modpanel.ban`
- `shotzokcore.modpanel.mute`
- `shotzokcore.modpanel.customreason`
- `shotzokcore.modpanel.exempt`
- `shotzokcore.modpanel.bypass-exempt`
- `shotzokcore.signmoderation.bypass`
- `shotzokcore.signmoderation.notify`

## Admin Panel

Command:

```text
/adminpanel
```

Alias:

```text
/apanel
```

Permissions:

- `shotzokcore.adminpanel.use`
- `shotzokcore.adminpanel.reload`
- `shotzokcore.adminpanel.wipe`

Security model:

- `plugins/ShotzokCore/data/private/admin-auth.yml` schema v1 is the sole authentication authority after migration.
- UUID authorization is authoritative. Migrated name-only entries remain accepted only until they can be durably bound to a UUID; the store records current and historical display names separately from credentials.
- First open generates a per-player admin key only after the private store has been atomically written and strictly read back.
- The key is returned for display once after durable success. A failed write shows no key and retains the old credential.
- Stored authentication data contains salt and hash, not the raw key. Hashing uses the SHA-256 `salt:key` scheme kept for compatibility with migrated credentials.
- The key line is clickable to copy.
- Sessions are remembered for configured minutes.
- `/adminpanel lock` clears the remembered session.
- `authorization.uuids` and `reset-requests.uuids` in the private file replace the former public allow/reset lists. Use `/adminpanel reload` or restart after an intentional private-store edit.
- A reset request rotates the credential atomically on the next Admin Panel access attempt and invalidates the remembered session only after durable success.
- Startup and `/adminpanel reload` treat the private store and the public
  `admin-panel.yml` as one unit (`AdminPanelReload`): the whole public file is
  strictly validated first (read-only), then the private store is bootstrapped,
  then the public config is loaded, and only when all three succeed are store
  and config swapped in together. A rejected reload keeps the previous valid
  state; if there was none (startup already rejected the file) the panel stays
  locked. A reload used to unlock a panel that startup had correctly locked
  (for example `security.remember-minutes: 0`) by marking authentication valid
  before the public file failed, leaving the panel usable on an empty config.
  No credential is ever generated while the panel is locked, and the one-time
  key display always contains the key: the shipped lines are the code default
  when `messages.key-generated` is missing, and a `&f%key%` line is appended
  when the owner's lines contain no `%key%`.
- Chat prompts (player search, and the admin key on clients without dialogs,
  i.e. Bedrock) expire after `input.timeout-seconds` (code default 60, bounded
  10-300, same key as the Mod Panel; not in the shipped file) with
  `messages.input-expired` (code default "&7Admin panel input expired. Run
  /adminpanel to try again."). A wrong key re-arms the chat prompt with
  `messages.key-retry-prompt` (code default "&eType your admin key again, or
  type &ccancel&e to stop."); a dialog client gets the dialog again. Once the
  failed-attempt limit is hit the prompt is not re-armed, so later chat is no
  longer swallowed as key attempts; run `/adminpanel` again after the cooldown.
  Prompt messages accept `%seconds%`.

`admin-panel.yml` now contains UI and policy configuration only. Never publish
`data/private/admin-auth.yml` or its private migration backups.

Admin panel pages include:

- player search
- player action submenus
- keyshop admin helper
- level helper
- safe command helpers
- server state
- Free Keys campaign creation, scheduling, history and claim stats
- player snapshot
- maintenance controls
- spawn set confirmation
- data reset tools
- guarded full player wipe for online targets

Audit log:

```text
plugins/ShotzokCore/logs/admin-panel.log
```

Player data reset backups:

```text
plugins/ShotzokCore/backups/player-data/
```

Data reset tools are double-confirmed and reset through module services to avoid cached data restoring old files.
The `all` and `full` scopes require `shotzokcore.adminpanel.wipe` wherever they
are reached from (the Data menu, its final confirmation, or `/adminwipe`); the
menu hides those buttons without it, and a denied attempt is audit-logged.
Buttons whose `scope` is not a supported reset scope are not shown. The retired
Daily Quests button (`menus.data-actions.buttons.quests`) is removed from owner
files by the public-config migration. The bundled `admin-panel.yml` still
contains it (bundled configs are hash-checked by the config release tests, so
they change only in a deliberate config release), and the migration removes it
on first load.
Full player wipe also clears the live inventory and ender chest, resets the Keys currency to 0, vanilla XP, untyped vanilla statistics such as playtime/kills/deaths, and awarded advancements. Full wipe requires the target to be online.
The Keys currency is the one Keys id, `keyshop.yml`'s `currency`
(`ShotzokCorePlugin.keyCurrency()`). `admin-wipe.currency` in
`admin-panel.yml` is no longer used; when it differs from the Keyshop currency
a one-time console warning says it is ignored. If the Keys reset fails
(Keyshop or ExcellentEconomy unavailable, or ExcellentEconomy refuses the
change) the rest of the wipe still stands, but it is reported as partial: the
audit log records `player-data-reset-partial ... keys=not-reset error=...`
and staff get `messages.data-reset-partial` (code default "&eReset &f%scope%
&edata for &f%player%&e, but their Keys balance was &cNOT&e reset:
&f%error%&e. Reset it manually. Backups: &f%backups%&e.").
The Data menu is offered for offline players, and the homes, levels, settings
and all scopes reset offline players by UUID (homes/settings files, the
AdvancementXP record, Challenge rows and vanish state need no live player).
Only the full scope needs the target online; its button answers
`messages.player-offline` for an offline target.
Player heads in the Players page are bound to the UUID they were rendered for,
so a join or quit between opening the page and clicking can no longer open a
different player.

Tebex can run `/rankpurchased <player>` or `/keyspurchased <player>` after a purchase. If the player is online, the configured actionbar notification is sent immediately. If they are offline, the notification is queued in `plugins/ShotzokCore/data/purchase-notifications.yml` and shown the next time they join.
Queue entries are keyed by UUID when Paper's user cache knows the name (no
blocking lookup) and otherwise by an escaped name, so a Bedrock `.steve` and a
Java `steve` can no longer share one slot. On join both keys are drained. The
file is read once and kept in memory, every change is written atomically, older
`pending.<name>` entries are migrated on first read, and an unreadable file is
moved to `.corrupt-<millis>` rather than overwritten. A player who leaves within
the two-second join delay keeps the notification for the next join.

## TAB Integration

TAB should use ShotzokCore/LuckPerms placeholders/meta for cosmetics.

TAB's player-list name and scoreboard-team nametag must both consume the same
ShotzokCore placeholders. The original server used
`%shotzokcore_name_color%%player%%shotzokcore_suffix%` for the tab-list name,
and uses `%shotzokcore_name_color%` as the nametag `tagprefix` plus
`%shotzokcore_suffix%` as its `tagsuffix`. Rank prefixes may appear before the
name-colour placeholder. This prevents TAB from colouring the list name while
leaving the in-world nametag on a different team colour.

For the Keys balance, use the ExcellentEconomy placeholder:

```text
%excellenteconomy_balance_clean_keys%
```

ShotzokCore's personal scoreboard placeholders are:

```text
%shotzokcore_scoreboard_keys_line%
%shotzokcore_scoreboard_money_line%
%shotzokcore_scoreboard_kills_line%
%shotzokcore_scoreboard_deaths_line%
%shotzokcore_scoreboard_playtime_line%
%shotzokcore_scoreboard_ping_line%
```

Each placeholder returns an empty string when its matching `/settings -> Scoreboard` toggle is off. TAB therefore removes that entire line. The top-level Scoreboard setting runs `tab scoreboard on/off %player% -s`, including on player join, so ShotzokCore remains the source of truth instead of TAB's own remembered toggle state.

The original TAB scoreboard ordered these as Keys, Money, Kills, Deaths,
Playtime and Ping, with a one-second refresh for each personal line. The
retired `%shotzokcore_scoreboard_level_line%` and
`%shotzokcore_scoreboard_rebirth_line%` placeholders still resolve, but always
to an empty string. No TAB configuration is shipped with this repository.

ShotzokCore also exposes the optional pinned-Challenge scoreboard line:

```text
%shotzokcore_scoreboard_challenge_line%
```

The placeholder returns the configured `pinning.line` or `pinning.ready-line` from `challenges.yml` while a current Challenge is pinned. It returns an empty value when no Challenge is pinned or pinning is disabled, so TAB hides the line. The original server placed it below Ping with TAB's default placeholder refresh interval.

## Suggested Default Permissions

Default group (all of these already default to `true` in `paper-plugin.yml`;
list them explicitly only if your LuckPerms setup removes defaults):

```text
shotzoksettings.use
shotzoksettings.menu
shotzokcore.ignore.use
shotzokhomes.use
shotzokspawn.use
advancementxp.top
shotzokcore.sell.use
shotzokcore.worth.use
shotzokcore.auction.use
shotzokcore.auction.sell
shotzokcore.auction.buy
shotzokcore.bank.use
shotzokcore.moneyshop.use
shotzokcore.money.balance
shotzokcore.money.pay
shotzokcore.money.paytoggle
shotzokcore.keyshop.use
shotzokcore.profile.use
shotzokcore.rules.use
shotzokcore.links.store
shotzokcore.links.discord
shotzokcore.links.website
shotzokcore.guide.use
shotzokcore.whatsnew.use
shotzokcore.whatsnew.review
shotzokcore.ranks.use
shotzokcore.ranks.check
shotzokcore.creator.use
shotzokcore.challenges.use
shotzokcore.tpa.use
shotzokcore.tpahere.use
shotzokcore.tpa.accept
shotzokcore.freekeys.use
shotzokcore.report.use
shotzokcore.bug.use
shotzokcore.doublejump.use
shotzokcore.bounty.use
shotzokcore.bounty.add
shotzokcore.rtp.use
shotzokcore.rtpportal.use
shotzokcore.event.use
shotzokcore.discord.link
```

Rank+ additions:

```text
shotzokhomes.limit.9
shotzokcore.keyshop.minute-key
shotzokcore.kill-rewards.rank
shotzokcore.challenges.autoclaim
shotzokcore.tpa.cooldown.short
shotzokcore.doublejump.rank
shotzokcore.auction.limit.rank
```

Remember: the Challenge auto-claim permission only unlocks the personal setting. Players still choose ON or OFF.

Optional quality-of-life permissions:

```text
shotzokhomes.teleport.instant
shotzokhomes.cooldown.fast
shotzokspawn.teleport.instant
shotzokspawn.cooldown.fast
shotzokspawn.cooldown.bypass
shotzokcore.rtpportal.instant
shotzokcore.rtpportal.cooldown.bypass
```

Staff/admin permissions should be granted carefully and should not be part of default/rank+. Especially sensitive nodes include `shotzokcore.adminpanel.*`, `shotzokcore.freekeys.admin`, `shotzokcore.freekeys.eligibility-bypass`, `shotzokcore.modpanel.*`, `shotzokcore.afkarea.admin`, `shotzokcore.reports.staff`, `shotzokcore.broadcast.use`, `shotzokcore.vanish.use`, the `shotzokcore.vanish.ability.*` nodes, and all reload/admin nodes.

Phase 7 economy operations are especially sensitive:
`shotzokcore.money.admin.inspect`, `.adjust`, `.reconcile` and
`shotzokcore.auction.admin.inspect`, `.cancel`, `.integrity`. Their parent
permissions default to operators only.

Challenge pool editing uses `shotzokcore.challenges.admin` and defaults to operators only.

Staff analytics uses `shotzokcore.analytics.view` (in-game `/analytics` and, for
linked Discord staff with a staff role, the Discord `/analytics` command) and
`shotzokcore.analytics.admin` (`/analytics reload`, and seeing vanished staff as
online in a player lookup). Both default to operators only; grant `view` to the
staff group in LuckPerms so Discord staff can use the bot command.

## Troubleshooting

### A config option came back

Check whether it is a safety scalar/default or an owner-managed collection entry. Missing safety options are intentionally restored. Deleted owner-managed products/buttons/categories should stay deleted. Review the newest backup in `backups/configs` and the startup migration log before editing again.

### Sell-earnings Challenge progress does not increase

Check all of the following before intervening:

- the sale reached the durable `COMPLETED` receipt/outbox state
- Challenges reported healthy/ready at startup
- the receipt completed while the matching definition was active in that persisted cycle
- the receipt line material exactly matches one of that definition's `sell-materials`
- the line quantity, unit cents, subtotal and receipt total pass validation
- the Challenge cursor is advancing and no quarantine/retry diagnostic identifies the receipt

Generic Money credits, transfers, future AH activity, admin adjustments, item
movement, hoppers and legacy collector events intentionally never count. A
durably consumed no-match receipt is a permanent no-op and does not become
eligible after the selection changes.

### Back/Escape opens the wrong menu

Reproduce from the original entry point. Direct commands intentionally close,
while pages opened from `/menu`, `/shop` or `/guide` carry a return target. Do not
manually append internal `__...` arguments in player help or aliases.

### TPA confirmation appears even though it is disabled

This is expected for unsafe destinations. `safety.force-confirmation-for-unsafe` overrides both normal confirmation preferences. The Accept lore explains the detected reason.

### AFK rewards do not run

Check `afk-rewards.yml` enablement, configured areas, reward amounts and Keys
availability. Outside an AFK area the account needs a configured rank permission.
Check the console for rejected legacy AFK imports or invalid reward settings.
No linking or IP verification is required.

### Dialog does not appear

Check `client-support.dialogs.enabled`, the configured minimum ViaVersion protocol, and Floodgate/Bedrock detection. Supported modules intentionally use chest fallbacks for older or incompatible clients.

## Production Checklist

Before putting a new build on a live server:

- Stop the server before replacing the JAR.
- Run the clean test/build command and verify zero test failures.
- Hash the built JAR and the installed JAR; both hashes must match.
- Start the server and wait for the `Done (...)` line.
- Confirm ShotzokCore enabled without errors, then use a normal `stop`.
- Run `/plugins` and verify required integrations are enabled.
- Confirm ExcellentEconomy exposes only exact `keys`, Vault exposes no Economy provider or Money command, existing Keys balances are unchanged, and ShotzokCore Money reports `READY`.
- Review your `sell.yml` prices, including every remaining `$0.01` all-items-sellable fallback; a missing live entry must block Sell.
- Test `/sell` success, renamed-item rejection, duplicate Sell clicks, close/logout, a full-inventory retained return, restart recovery and one currently authenticated direct Keyshop item.
- Confirm PacketEvents shows one green `$...` line while a server-side serialization/hash comparison proves the ItemStack itself is unchanged.
- Run a Money/Sell reconciliation after testing and preserve any `MANUAL_HOLD` sale, playerdata and logs for operator review.
- Use module reloads only after YAML edits; restart after Java/JAR changes.
- Test `/menu`, `/settings`, `/home`, `/spawn`, `/challenges`, `/keyshop`, `/rules`, `/store`, `/discord`, `/website`, `/tpa`, `/report`, and `/bug`; verify `/level`, `/quest` and their former aliases are unknown.
- Verify settings categories are white initially, selected green, and inactive grey.
- Change a setting or save a home, run a normal `stop`, restart, and confirm the change survived (verifies the async save flush).
- Complete one mixed-material `/sell`; verify only matching active definitions gain their exact receipt-line cents and that unrelated materials do not count.
- With two known players, fund one through `/sell`, verify exact `/balance` and
  `/money`, then test one atomic `/pay` (including the payment tax),
  insufficient funds, self-pay, `/paytoggle` rejection/re-enable, the
  configured offline policy, and restart persistence. Confirm the payment
  creates no Challenge progress/outbox row and changes no Keys balance.
- Restart before and after outbox acknowledgement and confirm receipt replay cannot add progress twice.
- Race manual and automatic claim once; confirm the configured Challenge Key reward is paid exactly once.
- Stop between reset-intent preparation and completion, restart, and confirm
  the AdvancementXP/Challenge reset resumes before Challenges report `READY`.
- Restore an older AdvancementXP player YAML without its matching Challenge
  database and confirm that player's next claim is blocked rather than replayed
  or guessed.
- Confirm collector/item movement and direct Money credits do not create Challenge progress.
- Exercise one Phase 7 Money preview/confirm, a deliberately stale `set`, a
  duplicate token, read-only reconciliation, an ACTIVE Auction cancellation
  and seller reclaim. Confirm the admin adjustment is double-entry, the
  Auction return bytes/hash are unchanged, and neither operation affects Keys
  or Challenge receipts.
- Test a normal safe TPA, an unsafe TPA forced-confirmation path, multiple incoming requests, key charging, and refund on failure.
- Test two same-IP accounts receiving independent AFK payouts, outside-area rank eligibility, personal notifications, and no double payout for ranked accounts inside an AFK area. Verify `/alt` and `/alts` are unknown and absent from menus.
- Create one short Free Keys campaign from the verified admin panel, test its selected eligibility boundary, claim once, confirm another account can claim independently and each account's duplicate remains blocked, and verify history/paid totals after a full restart.
- Submit a report and bug, then assign/change status/add a note through `/reports`.
- If webhooks are configured, verify local report persistence still works while the webhook endpoint is unavailable.
- Test one keyshop purchase with a low-cost item.
- Test one admin panel login with a non-public key.
- Confirm `admin-panel.log` writes.
- Confirm player-data reset backups appear when used.

Keep private:

- `data/private/admin-auth.yml`
- `data/private/backups/admin-auth-migration/`
- `logs/admin-panel.log`
- `backups/player-data`
- production player data
- production LuckPerms data
- `data/alt-ip.key`
- `data/private/keyshop-provenance-v1.key`
- `data/economy/money.db` and `backups/economy/`
- `data/alt-groups.yml`
- `data/reports/`
- Discord webhook URLs (reports, bugs, dupe cases) and related environment values
- the Discord bot token (`discord.yml` `token` or its environment variable)
