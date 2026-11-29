# Changelog

## 2026-11-29 - 2.0.0

- ShotzokCore now targets Minecraft 26.x: Paper 26.1, 26.2 and 26.3 on Java 25. It compiles against the oldest of them (26.1.2), so it cannot use newer API by accident. It no longer runs on 1.21.11; use 1.0.1 there. Players on other client versions can still join through ViaVersion.
- Minecraft 26.x added 153 items. The bundled `sell.yml` prices them like their closest existing item. `sell.yml` `config-version: 3` adds those items to an existing file before its prices are validated, so a 1.21.11 `sell.yml` keeps loading after the upgrade. It never restores a price the owner removed, and it backs the file up first.
- Sounds named in config are now resolved through one helper, `ConfiguredSoundAdapter.byName`, instead of `Sound.valueOf` in 13 places. Paper has marked `valueOf` for removal.
- `paper-plugin.yml` declares `api-version: "26.1"`, so 1.21.x servers refuse the jar.
- `sell.yml` always holds prices for all 153 items 26.x added. A server on 26.1 or 26.2 skips the prices for items its release does not have yet, so a later server update needs no new prices. Unknown names outside that list are still rejected.
- WorldEdit really is optional now. RTP portals and double jump referenced WorldEdit classes directly, so ShotzokCore failed to enable on any server without WorldEdit or FastAsyncWorldEdit. All three selection readers (RTP portals, double jump, AFK areas) now share `WorldEditSelection`, which loads WorldEdit only when an administrator reads a selection.
- A fresh install now gets working Advancement Key rewards. `advancement-keys.yml` was never bundled, so a new server logged an ERROR and kept the rewards off. The reviewed table is now in the JAR and used only when neither an active table nor a live legacy `advancement-xp.yml` exists; existing tables and the legacy conversion behave as before.
- On a fresh install, the first config loaded (the startup banner) no longer fails because `plugins/ShotzokCore/` does not exist yet: the shared config loader creates a missing data folder before writing a config's first copy.
- Build and CI use JDK 25, the Paper 26.1.2 API and Mockito 5.25; `-PpaperApi=<version>` builds against another release. The tests pass on the 26.1.2, 26.2 and 26.3 APIs.

## 2026-11-29 - 1.0.1

- The shipped configs no longer carry ShotSurvival's name, links or stream. Server names now read "Your Server" or "the server", the store, Discord and website links point to `example.com` placeholders, the Discord bot advertises `play.example.com`, and the "Shotzok is live" broadcast preset became a generic "We are live" one with a placeholder channel. Built-in fallback texts and command descriptions follow the same rule. Existing installations keep their own config files; only new installations get the placeholders.
- The Discord `/help` page now shows the configured `server-address` instead of a hardcoded address.
- The `SHOTSURVIVAL_*` environment variable names for the Discord token and the report, bug and dupe webhooks are unchanged, so existing setups keep working.
- Corrected the third-party list in `NOTICE` and the README. Not every bundled library is Apache-2.0: Trove, a JDA dependency, is LGPL-2.1, and two parsers inside Jackson are MIT. The LGPL-2.1 text is now in `licenses/` and inside the JAR at `META-INF/LICENSE-LGPL-2.1.txt`.

## 2026-11-28 - Open-source release

- Published ShotzokCore as open source under the GNU GPL version 3 or later, with the additional terms in `NOTICE` (keep the credits, no false attribution, no trademark rights). The plugin JAR now carries `LICENSE` and `NOTICE` under `META-INF/`.
- Contributions are signed off under the Developer Certificate of Origin (`DCO`); a pull-request check enforces it. See `CONTRIBUTING.md`.
- The LuckPerms API now comes from Maven (`net.luckperms:api:5.5`), so building no longer needs any local plugin jar.
- ShotSurvival itself closed on 25 October 2026; this is the code as it last ran, without the server's worlds, player data or private configuration.

## 2026-10-02

- Added rank perks: listings by players with `shotzokcore.auction.limit.rank` last seven days, and players without `shotzokcore.keyshop.minute-key` get a 60-second RTP cooldown. A rank perk can never be worse than the non-rank value.
- Upgraded events with loot, kill counts that credit respawn-anchor kills, automatic spectating after death, arena border and floor controls, and a victory celebration. Event admin actions use `shotzokcore.event.admin` instead of operator status.
- Added underground anti-ESP (`anti-esp` in `rtp-portals.yml`, needs PacketEvents): distant terrain below Y=0 is masked and distant underground entities are hidden in outgoing packets only, with a reduced view distance underground. It never makes players Bukkit-hidden, so TAB, `/tpa`, `/pay` and vanish are unaffected. `shotzokcore.antiesp.bypass` is not granted to operators by default.

## 2026-09-19 to 2026-09-29

- Added the bank and physical cash (`bank.yml`, `/bank`, `/deposit`, `/withdraw`) with staff duplication review (`/dupe`). See `docs/BANK-CASH.md`.
- Added the optional Discord bot (`discord.yml`): account linking, staff channels for reports, bugs and cash cases, server status, and optional LuckPerms role sync. See `docs/DISCORD.md`.
- Added the helper panel (`/helperpanel`), a reduced moderation panel for helpers (default permission `shotzokcore.reports.staff`).
- Added staff analytics (`analytics.yml`, `data/analytics/analytics.db`): sessions, new players, D1/D7 retention, peak and average online, session length (average, median, buckets, bounce rate overall and for new players), feature use per command, Money totals read from the ledger and update-review ratings. Staff read it with `/analytics [today|yesterday|7d|30d]` or `/analytics player <name>`; the Discord bot posts daily and weekly reports to a private `channels.analytics` and offers an ephemeral `/analytics` command with the `/staff` authorization. No IP addresses or chat are stored.
- Added the "What's new" update book: a configurable written book (`update-book.yml`, shipped disabled) that opens once per edition when players join, with an optional date window, Bedrock chat fallback, and `/whatsnew` (`/updates`, `/changelog`) to reread, preview or reload it.
- Players can review an update from the book (`/whatsnew review`: dialog, or a chat prompt on Bedrock, with an optional 1-5 star rating). Reviews are saved in `data/update-reviews/` first, listed for staff with `/whatsnew reviews`, and posted by the Discord bot as an embed when `discord.yml` sets `channels.reviews`.
- Reduced teleport lag: `/home`, `/spawn` and staff home teleports preload the destination chunk during the warmup and move with an asynchronous teleport, so an unloaded destination no longer loads on the server thread. RTP gains an optional `engine.generate-chunks: false` (code default `true`) for pregenerated worlds, so failed candidates no longer generate terrain. The item-worth packet listener now ignores non-inventory packets before any lookup and caches its rendered line.

## 2026-09-07

- Removed Alt Manager commands, menus, account groups, IP verification and reward pooling. AFK and rank rewards now use independent account timers and pay that account's Keys balance.
- Added `afk-rewards.yml` with a one-time import of existing AFK settings; legacy account files and all existing Keys balances remain untouched.
- Made Free Keys claims personal while retaining historical claims and duplicate-payment protection for the actual claimant. PvP keeps its existing pair-based anti-farming rules.

## Earlier changes

- Spread `/rtp` destinations away from the world center with a migration-safe configurable exclusion radius.
- Mirrored successful `/pay` confirmations to both action bar and chat.
- Added a configurable tournament-final First to 1-10 series with persisted scores, fresh-world rematches, automatic finalist enrollment, and one-time champion rewards.
- Allowed normal ground-item pickup while `/sell` is open, including after moving a full-inventory stack into the Sell chest.
- Added crash-safe shulker-content selling: eligible contents are sold, unsellable contents stay in place, and the shulker itself is returned.
- Added permission-gated `/event spectate` with durable location/game-mode recovery and event-world escape protection.
- Fixed block-budget gear surviving the hit that reduces its remaining blocks to zero.
- Added `/nightvision` (`/nv`) as a direct Night Vision-setting toggle and delayed reconnect restoration until after login effect synchronization.

## 2026-08-24

- Removed join and leave messages, including their Settings option.
- Added immediate confirmation feedback for `/tpaccept`.
- Kept existing homes accessible after a player's rank expires.
- Restored the previous Auction House view after a purchase.
- Improved Settings performance and safe config migration.
- Restored compatibility with previously released AH, Bounties and Worth configs.
- Added a master-only Alt Manager button and `/alt resetip` command to move an account group to the master's current IP, protected by a persistent 7-day cooldown.
- Fixed the worldwide minute-key permission for rank/media players when their account has no valid Alt group or current verified IP; valid groups still batch exactly one contribution per eligible account to the master.
- Added three-stage tournaments that reuse saved event presets, freeze one registration roster, automatically move eligible online players into rounds two and three, advance two stage winners into a final, and run prize commands only for the tournament champion.

## Sell Axe and shulker sell rules

- Added the 1,200-Key Sell Axe with a signed 15-hour lifetime and protected chest sales.
- Empty shulkers now sell; filled shulkers retain their shell and rejected contents.
- Checked custom names on shulker shells and raw custom-name components; an ominous banner item name no longer masks an anvil rename.
- Chest escrow uses Money schema v9, exact source snapshots, verified region saves, and existing atomic payment/history/challenge receipts.
- Hardened expired gear removal around economy inventory transfers and Sell Axe chest journals; added cursor-shulker and opened entity-storage sweeps, saturated the block counter without overflow, and kept chests intact when a Sell Axe expires between sweeps.
- Sell Axe activation now replaces a completed chest break with a sale; the chest remains intact and right-click only opens it.
- Restored enabled `/nv` after totems, milk, or other Night Vision removals without requiring the player to toggle it again.
