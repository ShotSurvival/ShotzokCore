# ShotzokCore config release deployment

This runbook installs the reviewed 40-file public owner-config package on an
existing ShotzokCore installation. The package is a ZIP containing the files
from `production-configs/` under `configs/`, a `SHA256SUMS.txt`, and a copy of
this runbook as `DEPLOYMENT.md`. The archive deliberately excludes the plugin
JAR, `paper-plugin.yml`, databases, player data, private admin authentication,
alt/IP state, campaign claims, reports, logs, backups, and server
configuration.

A fresh installation does not need the package: on first start the JAR creates
its config files from its bundled defaults, which tests keep byte-identical to
`production-configs/`. `advancement-keys.yml` is a special case: an existing
active table is always kept, a live `advancement-xp.yml` from an older install is
converted, and only a fresh install gets the bundled table.

## Prerequisites

1. Stop the server and take a recoverable backup of the complete
   `plugins/ShotzokCore` directory, including SQLite WAL files.
2. Verify the release JAR and config archive against their published SHA-256
   values. Review the 40 public configs offline; never use a plugin-manager
   reload to replace the JAR.
3. Before replacing `admin-panel.yml`, start the new JAR once with the
   existing legacy public file; current JARs include the migration that moves
   admin authentication out of the public file. Verify that
   `data/private/admin-auth.yml` was created, passes strict readback, has
   restricted filesystem permissions, and permits an authorized test while
   denying an unauthorized test. Do not print or copy any credential. Abort if
   migration, cleanup, permissions, or auth verification fails.
4. Configure `SHOTSURVIVAL_REPORT_WEBHOOK` and
   `SHOTSURVIVAL_BUG_WEBHOOK` in your hosting panel (for example Pterodactyl)
   or the process environment before replacing `reports.yml`. The reviewed
   template intentionally has no literal webhook fallback.
5. Keep the active `advancement-keys.yml`. The preserved
   `advancement-xp.yml` remains a legacy conversion source only; an existing
   active Key table always wins and must never be replaced from legacy XP.
6. Maintenance allowlists are deliberately empty in the public archive because
   player names and UUID mappings are identity data. Restore `allowed-players`
   and `allowed-player-names` offline from the secured backup after reviewing
   each entry. Do not print, commit, or paste the mapping into deployment logs.

## Install while stopped

1. Replace `plugins/ShotzokCore.jar` with the separately verified release JAR.
2. Extract the archive to a staging directory and verify `SHA256SUMS.txt`.
3. Compare every staged config with the current owner file. Apply the reviewed
   public files offline; do not copy state directories or `paper-plugin.yml`.
   Restore the reviewed Maintenance allowlists from the secured backup before
   startup; an empty list intentionally grants no named-player bypass.
4. Keep all private and runtime-state files in place. In particular, preserve
   Money and Challenge databases, private auth, player settings, homes,
   vanish, AFK/alt mappings, RTP cooldowns, event state, reports, Free Keys
   claims, and Advancement claims.
5. Start the server normally and wait for its `Done` line. Do not use
   `/reload`, PlugMan, or another hot-unload tool.

## Lifecycle matrix

These owner configs support their bounded module reload after an offline edit:

| Command | Configs |
| --- | --- |
| `/afkarea reload` | `afk-rewards.yml` |
| `/adminpanel reload` | `admin-panel.yml` |
| `/ah reload` | `auction-house.yml` |
| `/bank reload` or `/dupe reload` | `bank.yml` |
| `/bounty reload` | `bounties.yml` |
| `/broadcast reload` | `broadcast.yml` |
| `/challenges reload` | `challenges.yml` |
| `/doublejump reload` | `double-jump.yml` |
| `/event admin reload` | `events.yml` |
| `/guide reload` | `guide.yml` |
| `/home reload` | `homes.yml` |
| `/keyshop reload` | `keyshop.yml` |
| `/store reload`, `/discord reload`, or `/website reload` | `links.yml` |
| `/maintenance reload` | `maintenance.yml` |
| `/modpanel reload` | `mod-panel.yml` |
| `/moneyshop reload` | `money-shop.yml` |
| `/profile reload` | `profile.yml` |
| `/ranks reload` | `ranks.yml` |
| `/reports reload` | `reports.yml` |
| `/rtpportal reload` | `rtp-portals.yml` (RTP ranks and underground anti-ESP) |
| `/rules reload` | `rules.yml` |
| `/sell reload` | `sell.yml` |
| `/settings reload` | `settings.yml` |
| `/spawn reload` | `spawn.yml` |
| `/tpa reload` | `tpa.yml` |
| `/whatsnew reload` | `update-book.yml` |
| `/analytics reload` | `analytics.yml` |
| `/vanish reload` | `vanish.yml` |
| `/worth reload` | `worth.yml` |

The following files are startup-only and require a normal restart:

- `advancement-keys.yml`
- `advancement-xp.yml`
- `advancement-xp-messages.yml`
- `economy.yml`
- `discord.yml` (disabled until guild/channel IDs and a YAML or environment token are configured)
- `economy-operations.yml`
- `free-keys.yml`
- `kill-rewards.yml`
- `leaderboards.yml`
- `money-commands.yml`
- `startup-banner.yml`

## Acceptance and rollback

1. Confirm ShotzokCore and required integrations are enabled with no config,
   migration, Money-routing, auth, or storage errors.
2. Verify Admin auth without exposing credentials. Submit one disposable report
   and bug and verify delivery without printing webhook URLs.
3. Exercise read-only/reload paths across Money, Sell/Worth/Auction/Bounty,
   Settings/Profile/Leaderboards, TPA/Homes/RTP/Spawn/Events, Keyshop/
   Challenges, moderation, Free Keys, Links, and Broadcast. Use disposable test
   players and do not grant persistent rewards.
4. Confirm the active advancement Key table still wins over preserved legacy
   XP and that no Level/Rebirth UI has returned.
5. Stop gracefully and verify queues drain, databases close, and server ports
   close.

If any prerequisite or acceptance check fails, stop the server, preserve the
failure evidence without secrets, restore the complete backup and previous JAR,
and restart. Never hand-edit private auth or repair a live SQLite database by
copying only its main file.

## Upgrading older installations

The sections below apply only when you upgrade an installation that predates
the feature. A new command is registered only at server startup, so it needs a
restart with the new JAR. If you filter commands with a plugin such as
CommandWhitelist, also allow each new command root.

### AFK rewards replacing Alt Manager

AFK rewards are personal. On the first full restart, an absent
`afk-rewards.yml` imports AFK settings from the preserved `alt-manager.yml`.
When upgrading, let that import run before installing a replacement AFK template
so existing areas, reward values and deletions remain authoritative. Do not delete
old account/IP files or redistribute balances. `/alt` and `/alts` are removed;
old menu buttons are hidden at runtime without rewriting owner layouts.
Free Keys now checks the claimant UUID; historical claims remain recorded and
continue blocking their actual claimant, including unresolved payments.

### End entity exit

The optional End entity exit is configured with `/spawn entityexit set` while
standing at the desired Overworld landing area (`shotzokspawn.set`). The command
backs up `spawn.yml` and writes only `end-entity-exit`; it does not alter player
spawn. Existing installations keep vanilla entity routing until this is set.
There is no config-version bump or automatic replacement of owner coordinates.
`/spawn entityexit disable` restores vanilla routing. If enabled and its target
world is unavailable, the crossing is blocked instead of sending entities to
public spawn.

### Adding the Money Shop

Money Shop introduces Money schema v7 (a dedicated sink account). The existing
Money migrator makes and verifies a backup before upgrading v6. Back up
`data/money-shop` purchase journals and playerdata together with Money storage;
never delete a pending journal or roll back only one side of a purchase.
The new `money-shop.yml` is created only when absent; an existing file is never
defaults-merged. Review its unit purchase prices before opening the shop to
players; apply price/presentation updates explicitly to existing files, then use
`/moneyshop reload`. A new JAR alone does not update an existing shop config.
Do not downgrade the JAR against a v7 database; use the complete verified backup.

### Adding the update book

`update-book.yml` is new and ships with `enabled: false`, so the first start
with this JAR creates it from the bundled template and nothing pops up. Write
the notes under `book.pages`, set `edition` to a new value, set
`enabled: true`, then run `/whatsnew reload` and check `/whatsnew preview`.
The commands are `/whatsnew`, `/updates` and `/changelog`. Read state lives in
`data/update-book-seen.yml`; it is runtime data, not part of the public
package.

Update reviews (`/whatsnew review`) need no manual config step: on the next
start the loader merges the new `reviews` section, review messages and the
`sounds.review-submitted` sound into an existing `update-book.yml`. The book
pages are owner-managed and never touched, so an owner who already wrote pages
adds the `[Write a review]` click line (see the shipped last page) by hand.
Discord posting is off until the owner adds `reviews: "<channel id>"` under
`channels` in `discord.yml` (startup-only: restart). Reviews live in
`data/update-reviews/`; runtime data, not part of the public package.

### Adding staff analytics

`analytics.yml` is new; the first start with this JAR creates it from the
bundled template (`enabled: true`) and starts recording into
`data/analytics/analytics.db` (runtime data, not part of the public package).
Nothing is shown to players. Grant `shotzokcore.analytics.view` to staff
(default op). For Discord reports add `analytics: "<staff channel id>"` under
`channels` in `discord.yml` and restart; the channel must not be visible to
`@everyone`. The staff command is `/analytics`.

The detailed dashboard upgrades the analytics database from schema 1 to 2 after
creating its normal pre-migration backup in `data/analytics/backups/`. Existing
sessions and aggregates remain; action milestones and activity samples begin
at upgrade time. Never downgrade the JAR against the upgraded database; restore
the matching pre-upgrade analytics backup while stopped if rollback is needed.
Money's database schema and durability settings are unchanged.

Older `analytics.yml` files use bundled defaults for missing dashboard keys;
there is no config-version bump or requirement to replace the owner's file.
New display text, materials, slots and alert thresholds are under `dashboard`.
`/analytics reload` applies those settings. Changing `dashboard.exclude-staff`
requires a restart; the reload rejects that change and retains the active config.
Alert delivery uses the existing private analytics Discord channel and requires
sufficient history and sample coverage before sending a notification.

### Adding the helper panel

The `helper-panel` block in `mod-panel.yml` is a new protected owner section. Back
up the live file and add the shipped block once; preserve the rest of the file.
An absent block disables `/helperpanel`. The additive message keys `unmuted`,
`unmute-unconfirmed` and `helper-input-expired` merge safely through the existing
loader. `/modpanel reload` applies GUI configuration. See also
[the helper-panel rollout](CONFIG-SECURITY-DEPLOYMENT.md#helper-panel-rollout).

### Event and rank additions (2026-10)

No schema bump or replacement of existing owner files is required. Missing
`rank-benefits` in Auction/RTP, `combat`/`ground-removal`/`celebration` in
Events, and `anti-esp` in RTP use code defaults. Before rollout, check which
LuckPerms groups hold the two permission nodes these rank perks use:
`shotzokcore.auction.limit.rank` (Auction listing duration) and
`shotzokcore.keyshop.minute-key` (RTP cooldown). Listings already stored keep
their expiry, and existing RTP cooldown deadlines remain authoritative. Keep
PacketEvents 2.13 installed for terrain masking; `/rtpportal reload` also
reloads visibility. Compare the new optional leaves with the live owner files
before applying custom copy or settings; owner-deleted sections remain deleted.
Event survival snapshots/rewards still use the existing verified restore path.
