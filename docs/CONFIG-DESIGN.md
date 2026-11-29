# ShotzokCore Config Language

This document is the authority for new and deliberately redesigned ShotzokCore owner configuration (the YAML files a server owner edits). Existing files remain backward compatible and are not rewritten merely to adopt this language. Converting an existing live file is an offline, reviewed task; runtime loaders must never cosmetically reserialize an existing file.

## File grammar

Comments are English. YAML keys use `kebab-case`. Enum values, materials, sounds, and delivery values use `UPPER_SNAKE_CASE`. Booleans and numbers are unquoted. Player-facing strings use double quotes. Indentation is two spaces.

Every redesigned file starts with this exact ASCII header:

```yaml
# ============================================================
# SHOTZOKCORE - FEATURE NAME
# ============================================================
```

Sections use this exact form:

```yaml
# ------------------------------------------------------------
# SECTION NAME
# ------------------------------------------------------------
```

Use only relevant sections, in this order:

1. Header and concise legend
2. Metadata and `GENERAL`
3. `PERMISSIONS`
4. Feature behavior, limits, and cooldowns
5. Storage or security, when applicable
6. GUI, dialogs, and items
7. `MESSAGES`
8. `SOUNDS`
9. `OWNER-MANAGED` catalogues, definitions, or data

Header notes mention only behavior owners need to edit safely: formatting, exact empty behavior, placeholders, GUI slot rules, sound ranges, the reload command, and owner-managed warnings. Put a short commented example beside complex fields such as armor trims, enchantments, potion effects, RTP portals, challenge objectives, and permission limits. Do not add essays to simple fields.

## Text and colors

One string uses one syntax. Shipped defaults use ampersand formatting and `&#RRGGBB` hex colors. MiniMessage remains supported for a complete individual string. A string that contains recognized MiniMessage tags is parsed as MiniMessage; any ampersand codes in that same string remain literal for legacy compatibility. New defaults must never mix the syntaxes.

Dynamic placeholders are inserted as literal components after the configured template is parsed. A player name or owner value containing `<red>`, `&c`, or another formatting sequence cannot inject formatting.

The palette is:

| Role | Color |
|---|---|
| title and chrome | `&8` |
| primary | `&f` |
| secondary | `&7` |
| hint | `&#FFF000` |
| value and progress | `&#80FF00` |
| success | `&a` |
| destructive | `&c` |
| reward accent | `&6` |

Top-level player GUI titles may use an established small-caps style. Comments, YAML keys, lore, chat, and admin UI use readable normal English.

Canonical terms are `Back`, `Close`, `Previous Page`, `Next Page`, `Search`, `Filter`, `Sort`, `Refresh`, `Your Items`, `History`, `Returns`, and `ON` / `OFF` / `LOCKED`. `Balance`, `Price`, and `Worth` are distinct concepts and must not be substituted for one another.

## Empty values

Empty values are intentional and field-specific:

- Message `text: ""` sends no packet.
- `delivery: DISABLED` explicitly disables that message.
- Lore entry `""` is omitted.
- Lore entry `" "` renders one visible blank separator.
- Lore `[]` means no custom lore.
- An optional display-lore line `""` is omitted.
- Empty item names follow the contract of that specific item field; they are not globally accepted or rejected.
- Legacy empty scalars keep their historical read behavior and are never rewritten automatically.

During reviewed offline conversion, a legacy `null` lore entry may become `[]`
only when the feature's existing decoder proves that the entry produces no lore.
Likewise, a legacy empty entry that historically rendered a separator becomes
`" "`. These are semantic wrapper changes in reviewed templates, never runtime
migrations.

## Messages

The canonical shape is:

```yaml
messages:
  purchase-complete:
    text: "&aPurchased &f%item% &afor &6%price%&a."
    delivery: ACTION_BAR
```

Delivery is exactly `CHAT`, `ACTION_BAR`, or `DISABLED`. Unknown values reject the candidate configuration so the feature retains its last-known-good config. Blank text sends no packet. A legacy scalar and the existing `text` / `delivery` mapping remain readable through `ConfiguredMessageAdapter` without a write or migration.

A player setting that disables TPA chat suppresses only intended `CHAT` messages. `ACTION_BAR` safety and status feedback can still be delivered. Console delivery falls back to chat because a console has no action bar.

Feature-level composition fields such as `messages.prefix` are text controls,
not independently delivered message entries. TPA's legacy `use-actionbar`
field remains the fallback channel for scalar messages; a canonical entry's
typed `delivery` takes precedence.

## Sounds

The canonical shape is:

```yaml
sounds:
  success:
    enabled: true
    sound: ENTITY_PLAYER_LEVELUP
    volume: 0.8
    pitch: 1.2
```

`volume` must be finite and between `0.0` and `10.0`; `pitch` must be finite and between `0.0` and `2.0`. The Bukkit sound identifier must exist even when the event is disabled. `enabled: false` disables only that event. A legacy sound-name scalar and the current mapping remain readable through `ConfiguredSoundAdapter`. Invalid values reject the candidate and cannot crash playback or replace a last-known-good feature config.

Older feature-local mappings that contain `sound`, `volume`, and `pitch` but no
`enabled` field remain readable as enabled. Reviewed canonical output always
writes the explicit flag; this compatibility default never rewrites the source.

## GUI items and context

The shared fields are `slot`, `material`, `name`, and `lore`:

```yaml
back-item:
  slot: 45
  material: ARROW
  name: "&#FFF000Back"
  lore:
    - "&7Return to the previous page."
```

Slots are zero-based and must fit the owning inventory. Materials must be usable items. Owners choose slots; adapters do not relocate them. Common validation applies only when these four fields have identical behavior. Feature-specific fields, empty-name rules, click authority, and transaction checks stay in the owning feature.

`Back` and `Close` keep their distinct navigation behavior. The internal `__menu` context is command-routing state, not owner-facing configuration; parsing a GUI item must not add, remove, or reinterpret it. A visual item never grants permission or transaction authority.

## Disabling a control with slot `-1`

A control slot of `-1` hides that control entirely. It is the single documented
"off" value; every other out-of-range slot remains a hard configuration error,
so a typo such as `54` still fails loudly instead of silently removing a button.

```yaml
# Hide the Sell shortcut from the Auction House control row.
browse:
  slots:
    sell: -1
```

Supported today by `auction-house.yml` and `bounties.yml`. Other files still
reject `-1`; adding it to one is a deliberate change, not automatic.

`com.shotzok.core.ui.GuiSlot` provides the shared behavior. Extending it to
another GUI means three things, and missing any one of them fails differently:

1. **Validate** through `GuiSlot.validateControlRow` (controls confined to one
   row) or `GuiSlot.validate` (slots anywhere in an inventory). Both accept the
   sentinel and exclude disabled slots from the uniqueness check. This matters:
   several disabled controls all hold `-1`, so a naive uniqueness test rejects
   them and fails the whole file closed.
2. **Guard rendering** with `GuiSlot.enabled(slot)` so nothing is written to
   slot `-1`.
3. **Guard click handling** the same way. A disabled slot that still reaches a
   `slot == controlSlot` comparison produces an invisible but clickable button,
   which is the failure most likely to be missed in review.

Both current implementations follow the same shape: a private `setControl`
helper for rendering and a private `matches(clickedSlot, controlSlot)` helper
for clicks. Copy that pair rather than open-coding the checks.

Disabling a control does not disable the behavior behind it. Hiding the Search
button does not disable `/ah <query>`, and hiding Previous or Next does not
change pagination; those remain reachable by their commands and by existing
navigation.

## Owner-managed sections

An `OWNER-MANAGED` warning is permitted only when the exact path is protected by `OwnerConfigProfile` / `ConfigMergePolicy`. Protected ancestors also protect their descendants, and protected descendants prevent an absent ancestor from being restored. Unknown keys remain untouched.

The tables below list the protected roots of each file, and each row must match that file's loader protection profile. Tests parse the Keyshop/TPA, staff and security, world and travel, and communication rows and fail when a row and its profile disagree (`ConfigLanguageRepresentativeTest`, `C5StaffSecurityCanonicalConfigTest`, `C6WorldTravelCanonicalConfigTest` and `C7CommunicationCanonicalConfigTest`). Keep each row on one line in its existing format, and change a row only together with its profile. The immutable source fixtures for these templates live in `shotzok-core/src/test/resources/config-design/`.

The Keyshop and TPA representative fragments use these roots:

| File | Protected roots |
|---|---|
| `keyshop.yml` | `currency`, `luckperms`, `timed-key-reward`, `timed-gear`, `sounds`, `preview`, `balance-item`, `back-item`, `status`, `main-menu`, `category-menu`, `confirm`, `colors`, `suffixes`, `gear`, `messages` |
| `tpa.yml` | `economy`, `requests`, `safety`, `cooldown`, `composer-dialog`, `composer-fallback`, `outgoing-confirm-gui`, `incoming-confirm-gui`, `chat-buttons`, `messages`, `sounds` |

The economy templates use these loader profiles:

| File | Protected roots |
|---|---|
| `economy-operations.yml` | `enabled`, `permissions`, `confirmation`, `pagination`, `reason`, `rate-limit`, `messages` |
| `worth.yml` | `enabled`, `permission`, `gui`, `search`, `search-input`, `messages`, `sounds` |
| `auction-house.yml` | `enabled`, `listing-duration-seconds`, `limits`, `worker`, `permissions`, `confirmation`, `browse`, `search`, `search-input`, `purchase`, `shulker-preview`, `yours`, `messages`, `sounds`, `rank-benefits` |
| `bounties.yml` | `enabled`, `permissions`, `limits`, `policy`, `head-opens-add-flow`, `notifications`, `currency-symbol`, `gui`, `search-input`, `add-input`, `sounds`, `messages` |

Sell's `prices` mapping uses a dedicated strict catalogue loader rather than
`OwnerConfigProfile`. It rejects a removed or malformed price without restoring
or rewriting it, so its comments describe that fail-closed behavior without an
`OWNER-MANAGED` label.

The progression templates preserve two distinct Advancement
authorities. `advancement-keys.yml` is the active owner reward table. When it is
absent, the strict loader reads the preserved `advancement-xp.yml` once and
creates the active table with `max(1, round(XP / 10))`; it never overwrites or
deletes the legacy source. `advancement-xp-messages.yml` remains a separate
legacy scalar/list message surface. Since 2.0.0 the reviewed `advancement-keys.yml`
is also bundled, but only as the last choice: an existing active table wins, then
a live legacy XP table is converted, and only a fresh install with neither gets
the bundled table. It holds Key rewards only and does not reactivate the retired
Level/Rebirth product. These files use preserved-owner
wording rather than an `OWNER-MANAGED` label because they do not use an
`OwnerConfigProfile` merge.

The Challenge and Kill Reward templates use these enforced profile roots:

| File | Protected roots |
|---|---|
| `challenges.yml` | `enabled`, `database`, `consumer`, `schedule`, `selection`, `pinning`, `definitions`, `gui`, `admin-menu`, `messages`, `sounds` |
| `kill-rewards.yml` | `rewards.rank-permissions` |

Challenge definitions remain the exact owner catalogue for categories,
objectives, sell materials, Money targets, and Key rewards. Automatic farm and
hopper provenance, durable receipts, player progress, and claim state are
separate runtime data and are never serialized through this owner config.

The player-interface templates preserve these reviewed boundaries:

| File | Protected roots |
|---|---|
| `settings.yml` | `main-menu.buttons`, `settings`, `settings-categories`, `fallback-gui.category-slots`, `fallback-gui.setting-slots` |
| `leaderboards.yml` | `leaderboards-menu.entries`, `top-gui` |
| `profile.yml` | `gui.items`, `gui.slots` |
| `ranks.yml` | `menu.ranks`, `creator-menu.items`, `check-rank`, `messages` |
| `guide.yml` | `menu.buttons` |
| `rules.yml` | `rules`, `categories`, `gui.rule-slots`, `gui.category-slots` |

Settings uses its dedicated strict category-layout loader, and Leaderboards
uses its strict auxiliary-config lifecycle; the other four roots are enforced
by `OwnerConfigProfile`. Settings category order is shared by the native dialog
and chest fallback. Canonical templates give every listed setting a readable
display label; when an owner supplies that label, both renderers use it instead
of exposing the raw identifier. Legacy configs with an absent label remain
readable without a runtime cosmetic rewrite.

Leaderboard result inventories use five entry rows (`0` through `44`) and one
control row in a six-row inventory. Generic player and own-position lore use
the configured `%value%` for each metric. Removing the owner-managed entries
does not reactivate the retired Level/Rebirth leaderboard.

Ranks configuration controls presentation and the read-only `/checkrank`
selection/display policy; it never grants or changes LuckPerms data and does
not define Auction House listing authority. Permission requirements and
listing limits remain in their owning permission and Auction configs. Guide first-join
reminders retain their configured delay, duration, repeat interval, and action
bar delivery; Rules category navigation and the internal `__menu` return
context remain feature-owned command behavior rather than visual authority.

The public staff and security templates use these enforced roots:

| File | Protected roots |
|---|---|
| `admin-panel.yml` | `security.dialog`, `security.allowed-staff-uuids`, `security.allowed-staff`, `security.reset-keys`, `staff`, `messages`, `sounds`, `menus` |
| `mod-panel.yml` | `freeze.allowed-commands`, `litebans.ban-reasons`, `litebans.mute-reasons`, `sign-moderation`, `menus.players.player-slots`, `menus.reasons.reason-slots`, `helper-panel` |
| `reports.yml` | `categories.report`, `categories.bug` |
| `maintenance.yml` | `enabled`, `bypass-op`, `allowed-players`, `allowed-player-names`, `motd.line-1`, `motd.line-2`, `messages` |
| `vanish.yml` | `feedback`, `menu`, `container-view`, `messages`, `sounds` |
| `afk-rewards.yml` | `enabled`, `areas`, `rewards`, `messages` |

`admin-panel.yml` is public configuration only. The admin-auth migration moves legacy
authorization names/UUIDs, reset requests, identity history, salts, credential
hashes, and one-time credential authority into
`data/private/admin-auth.yml`. The private store must be written, strictly read
back, permission-restricted, and backed up before the legacy public paths are
removed. Canonical public templates never contain those paths.

Reports resolves each webhook from its configured environment variable first.
A blank literal fallback means outbound delivery is disabled safely while
local submission persistence remains available; the public template never
contains a real endpoint. Maintenance command changes continue to replace only
their declared top-level state blocks. Vanish state remains in
`data/vanish.yml`; retired Alt Manager groups and the private IP key remain
preserved in their old files and are no longer read or changed. None of those state files
is part of the universal owner-config language.

Vanish's optional `staff-heads.enabled` boolean defaults to `true` for existing
files and can be changed with `/vanish reload`. It controls private skin-head
displays for OPs and currently vanished staff; it never changes player gamemodes
or the real player's hidden state. No config-version bump or saved-state migration
is needed.

See `docs/CONFIG-SECURITY-DEPLOYMENT.md` for the required rollout order and
rollback conditions.

The world and travel templates use these enforced roots:

| File | Protected roots |
|---|---|
| `spawn.yml` | `spawn`, `end-entity-exit`, `teleport.bypass-warmup-permission`, `teleport.cooldown-permissions`, `teleport.sounds`, `messages` |
| `homes.yml` | `limits.permission-limits`, `teleport.cooldown-permissions`, `fallback-gui.home-slots`, `messages.help` |
| `rtp-portals.yml` | `enabled`, `defaults`, `command`, `engine`, `cooldown-store`, `safety`, `messages`, `sounds`, `portals`, `rank-benefits`, `anti-esp` |
| `double-jump.yml` | `use-permission`, `regions`, `tiers`, `effects`, `messages` |
| `events.yml` | `phases`, `join.countdown-broadcast-seconds`, `pre-game.allowed-commands`, `live.countdown-sound-seconds`, `live.allowed-commands`, `text`, `disconnect-policies`, `validation-labels`, `defaults.winner-commands`, `world-themes`, `messages`, `menus`, `sounds`, `combat`, `ground-removal`, `celebration` |

World coordinates and cuboid bounds are numeric location data, never GUI slot
indexes. GUI slots, where a feature exposes them, remain zero-based inventory
indexes. Spawn and Double Jump command mutations replace only their validated
location/region blocks. RTP portal source cuboids and `/rtp` command targets are
independent profiles: neither silently inherits the other's target, warmup, or
cooldown. Home locations, RTP cooldowns, and event runtime state remain in
their dedicated player/runtime stores and are not part of these owner configs.

Event themes are ordered material/height layers with an explicit biome and base
Y. Removed themes or layers are not restored. The join countdown keeps its
repeating task through the READY phase so the announced fight countdown reaches
the actual LIVE transition; canonical formatting does not alter that lifecycle.

The communication templates use these enforced roots:

| File | Protected roots |
|---|---|
| `broadcast.yml` | `menu.presets` |
| `links.yml` | `links` |
| `free-keys.yml` | `campaign`, `labels`, `messages`, `sounds`, `menus` |
| `startup-banner.yml` | `enabled`, `lines` |

Link destinations are owner-configured public data and must be absolute
`http` or `https` URLs without embedded credentials. Configured chat and hover
copy has interactive events removed before the one validated client-side URL is
attached; literal `%url%` replacement can never create formatting or a command
click. ShotzokCore never fetches or executes these URLs server-side.

Free Keys owner config defines campaign defaults, limits, labels, menus,
messages, and sounds. Active campaigns and claim reservations remain in the
separate `data/free-keys.yml` runtime store. `ALL_PLAYERS`, `NEW_PLAYERS`, and
`MAX_PLAYTIME` retain their feature-owned eligibility boundaries, and claim
publication remains durable-before-payout with pending reservations blocking a
replay after restart.

Startup banner `lines` accepts both the legacy text list and the canonical `|-`
block scalar. The canonical block preserves leading blank lines and visible
spaces as logical console lines. It is emitted once only after authoritative
Money startup and routing checks succeed; invalid configuration hides the
banner without rewriting the owner file.

`update-book.yml` (the `/whatsnew` update book) uses `OwnerConfigProfile`
with the single protected root `book`: the title, author and pages are the
owner's own notes and are never restored after deletion, while missing
scalars, messages, sounds and the `reviews` section (review limits, dialog
labels and Discord embed texts) merge in as usual. Book pages are the one place
where the palette above does not apply, because book paper is light; the
shipped pages use dark codes (`&0`, `&1`, `&2`, `&8`). Each page line is parsed
on its own, so one line may be ampersand and the next MiniMessage (including
click and hover, since the text is owner-written). `edition` and the
`schedule` dates must be quoted: an unquoted `2026-09-27` is a YAML timestamp
and is rejected rather than guessed. Enums (`show-mode`, `bedrock.fallback`)
are `UPPER_SNAKE_CASE`. Read state lives in `data/update-book-seen.yml` and is
not part of the owner config.

`analytics.yml` (staff analytics, `/analytics`) uses `OwnerConfigProfile` with
the single protected root `feature-usage.features`: the tracked command list
is the owner's, so a deleted feature is never restored, while missing
scalars, texts, messages and Discord fields merge in as usual (set a field's
`name` to `""` to hide it). Chat lines use `ConfigText`; the Discord templates
are Markdown with literal, escaped values, like `discord.yml`. Times are quoted
`"HH:mm"`, the weekday is `UPPER_SNAKE_CASE` (`MONDAY`), colours are
`"#RRGGBB"` and date patterns are Java `DateTimeFormatter` patterns with
English names. The Discord channel is `discord.yml` `channels.analytics`
(code default `""`, not in the shipped file). Recorded data lives in
`data/analytics/analytics.db` and is not part of the owner config.

The additive `dashboard` root owns seven staff pages, chest slots/materials,
Discord controls, shared metric templates and bounded alert rules. Missing leaves
have bundled fallbacks; an explicit `fields: []` stays empty. It does not change
the config version or protected feature catalogue. `dashboard.exclude-staff`
requires restart; other presentation/alert values reload with `/analytics reload`.
Invalid slots, materials, field types and thresholds reject the candidate. Older
owner text remains available through `/analytics chat`.

Example warning beside an actually protected catalogue:

```yaml
# OWNER-MANAGED: entries under colors are never restored after deletion.
colors:
  example:
    material: LEATHER_CHESTPLATE
    name: "&fExample"
    price: 100
```

The warning does not authorize runtime rewriting. Strict validation, required backup, atomic write, semantic readback, no-op byte stability, protected-path merge policy, and last-known-good publication remain the persistence contract.

## Discord, Mod Panel and Bank notes

These files follow the language above, with the feature-specific rules below.

`discord.yml` is a startup-only, whole-document owner config. It installs once
and never merges over owner changes. Discord templates use Markdown with literal
dynamic values; Minecraft linking messages use `ConfigText`. A nonempty private
`token` takes priority over the optional `token-environment-variable` fallback.
Shared templates keep `token` empty. `messages.minecraft.link-code` displays the
five-letter code with a clipboard click action; `link-code-hover` controls its
optional hover text. The code remains readable without clipboard support.
`messages.minecraft.unlink-confirm` is a clickable confirmation with the command
token held in its click action; `unlink-confirm-hover` controls the optional
hover text. Existing custom confirmation copy is retained until explicitly edited.
`channels.status` accepts text and announcement channels. `status.<state>` owns
the colour, title and description of each event; `embeds.status` owns its layout.
Older files keep their existing `embeds.server` template as a fallback, with
green/blue/yellow/red state colours. `staff-role-ids` accepts multiple quoted
staff access IDs; optional `role-sync.mappings.<name>` contains an effective
LuckPerms `permission` and unique Discord `role-id`. Empty role IDs are inactive.
Absent `role-sync.enabled` defaults to false; absent interval defaults to 60
seconds (allowed 15–3600). New auction/staff command, label, option and embed
leaves are opt-in additions to existing owner files; never restore deleted
entries through a defaults merge. New leaves require no config-version bump.
`auction-page-size` optionally overrides the global page size (1–15; default
template 5). `embeds.auction.listing.{name,value,inline}` repeats one field per
offer, while `embeds.auction.empty.{name,value}` owns the empty state. Missing
listing templates preserve the legacy `%entries%` description. Compact duration
labels fall back to `labels.auction-time` when absent. Owner Markdown is formatted
only around escaped data; dynamic text cannot create mentions or formatting.
Discord watchlists, event alerts, personal alerts and message reporting use
optional `features.*` booleans plus command, label and message leaves. Older owner
files retain code-level text and enabled feature defaults without being rewritten.
Money and Keys are public profile fields. See
[Discord operations](DISCORD.md).

The protected `helper-panel` subtree in `mod-panel.yml` configures `/helperpanel`:
access permission, GUI controls and reports return item. Shared `messages`,
`sounds`, `labels`, `safety` and `input` also apply. Deleted children stay deleted;
an absent whole block disables the feature. Add the block explicitly to older
live files. `/modpanel reload` validates both panel configurations together.

`mod-panel.yml` provides staff GUI labels, status/ping lore, player filters,
preset pagination, confirmation copy and bounded chat-input expiry. Ban/mute
presets are read-only imports from LiteBans `templates.yml`; the legacy local
reason lists no longer select manual punishments. Reload LiteBans successfully
before `/modpanel reload` after changing templates. The September 2026 staff GUI
redesign has its own byte-pinned source fixture in `config-design/c5/`; it does
not bump a config version or overwrite an existing owner's presentation. New
safe keys follow the existing merge policy, and existing presentation updates require an explicit
reviewed deployment. Lore preserves `" "` and dynamic values are literal
components through the shared `ConfigText` parser.

`bank.yml` uses whole-document strict owner authority. An absent file is installed
once; existing files are never defaults-merged. Its exact decimal tax rates,
bill denomination, gameplay limits, 27-slot Bank/detail menus, 54-slot review
queues, review actions/labels/input text, funding labels, cash text,
messages and sounds are configurable. `/bank reload` validates the candidate;
daily-rate changes begin at the next UTC midnight. Cash identity, backing and
recovery proofs are infrastructure, not owner-editable metadata.

`cash.sell-payout-threshold` optionally sets the strictly-exclusive sale threshold
for automatic whole-bill withdrawals (quoted exact amount; default `"1000.00"`).
The per-player `sell-cash-payout` Settings toggle defaults on. Neither addition
bumps a config version or restores deleted category entries; customized live
Settings layouts need an explicit additive label and Economy membership.

The withdraw screen uses Money Shop's quantity layout through `gui.steps`, with
custom amount entry behind its preview item. `webhook.embed` holds Discord
templates, ordered fields and per-status hex colours; absent/disabled embeds use
the existing explicit plain-text template. Minecraft colour codes are not used
in the Discord templates. Dynamic case values cannot inject mentions or Markdown.

## Compatibility matrix

| Value | Legacy | Current | Canonical | Runtime rewrite |
|---|---|---|---|---|
| text | ampersand scalar | ampersand or MiniMessage string | one syntax per string | never |
| message | scalar with feature fallback channel | `text` / `delivery` mapping | `text` / typed `delivery` mapping | never |
| sound | sound-name scalar | `enabled` / `sound` / `volume` / `pitch` mapping | same validated mapping | never |
| lore | string list | string list | `""` omitted, `" "` separator, `[]` none | never |
| GUI item | feature-local fields | feature-local fields | common `slot` / `material` / `name` / `lore` where semantics match | never |

Adapters decode into immutable candidates. They never call `save`, merge defaults, create backups, or publish partial state. OwnerConfigLoader remains responsible for strict YAML validation and last-known-good lifecycle before a decoder sees a candidate.

An offline reviewed template may incorporate an existing exact, tested config
version migration when the current decoder cannot consume the older shape.
The source fixture, allowed leaf additions or replacements, and stabilized
current-version result must be asserted explicitly. This never authorizes a
runtime cosmetic migration. The Auction House source fixture (config version
12) therefore retains every owner leaf while adding only the version 13 filter
wrapper and version marker required by the current immutable decoder.

A runtime version migration may also add an exact newly shipped leaf inside an
owner-managed root when the option otherwise remains undiscoverable in an
existing live file. It must bump a real config version, copy only the reviewed
new leaves, preserve every existing owner value, back up before writing, and
stabilize so a later owner deletion is never restored. A code fallback alone
does not make the new owner control visible and is not a substitute for this
one-time surface migration.

AFK rewards v1 replaces the retired Alt Manager file. If the new file is absent,
only AFK areas, rewards, enabled state and relevant messages are copied from the
legacy file into a new validated file. Existing new files win and legacy bytes
stay untouched. Removed owner sections are not filled from bundled defaults.
No account-group or IP state is imported.

Events v1 applies the same one-time rule to three-stage tournaments. It adds
only the new tournament messages and menu leaves plus the version marker. It
does not change saved event presets, kits, worlds, winner commands, or an
owner's existing event presentation. Deleting the tournament presentation
after v1 keeps it deleted.

Events v2 shortens the shipped between-round broadcast. Migration replaces
only the exact v1 staff-instruction string; an owner-customized or deleted
message remains untouched.

Events v3 adds only the event-spectator messages and updates the usage line
only when it still exactly matches the shipped v2 text. Owner-customized
messages remain unchanged, and deleting the new leaves after v3 does not
restore them.

Events v4 adds only the Tournament Builder `Final: First to X` item and the
three final-series broadcast leaves. It does not recreate a Tournament Builder
section the owner removed, it preserves customized messages, and a later
deletion remains deleted.

RTP v3 adds `minimum-distance-from-center` to the portal defaults and `/rtp`
target profile. Migration adds only those missing leaves when their parent
sections still exist, bounds the command value against an owner-customized
target size, and never recreates a removed `command` or `defaults` section.
The shipped command exclusion is now zero, including the center. Existing v3
owner values are preserved; this default change needs no version bump. Updating
an older installation to include spawn requires an explicit owner-file edit.
