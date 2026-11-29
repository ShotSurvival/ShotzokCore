# Discord bot

The bot is an internal ShotzokCore module using JDA 6.6.0, packaged with the
plugin. It opens an outbound Discord Gateway connection and needs no incoming
HTTP port or separate host. Stopping Minecraft disconnects the bot; a crash
cannot announce itself in advance.

## Setup

1. Create an application in the
   [Discord Developer Portal](https://discord.com/developers/applications)
   (New Application). On its **Bot** page, use Reset Token and copy the token.
   You do not need to enable any privileged gateway intent (Presence, Server
   Members or Message Content); the bot connects with JDA's light defaults.
2. Invite the bot to your Discord server (a "guild" in the API): on the
   **OAuth2 → URL Generator** page select the `bot` and `applications.commands`
   scopes and the View Channels, Send Messages and Embed Links permissions, then
   open the generated URL. Add Manage Roles only if you use
   [role sync](#luckperms-role-sync). Administrator is not required. Use a
   separate bot application for each server instance (for example a test server
   and a live server), so two processes never handle the same bot's commands.
3. Start the Minecraft server once so `plugins/ShotzokCore/discord.yml` is
   created, then paste the token into its `token:` value. Keep the token out of
   shared config copies and commits. Alternatively, leave `token: ""` and set the
   environment variable named by `token-environment-variable` (default
   `SHOTSURVIVAL_DISCORD_TOKEN`) for the server process. A nonempty YAML token
   takes priority.
4. In Discord, turn on Developer Mode (User Settings → Advanced) so you can
   right-click a server, channel or role and choose Copy ID. In `discord.yml`,
   set `guild-id`, the `channels` IDs (`reports`, `bugs`, `dupes`, `status`) and
   `staff-role-ids`. Quote every ID. Staff case channels must deny View Channel
   to `@everyone` and allow the intended staff roles and the bot; the bot refuses
   case delivery into a channel that `@everyone` can see. Review other role
   overrides too.
5. Replace the placeholders with your own server: `server-address` and
   `presence.playable` default to `play.example.com`, and `style.footer`,
   `embeds.server.title` and `embeds.help` say "Your Server".
6. Set `enabled: true` and restart. Check `/discord bot status` in Minecraft, the
   startup log, that the slash commands appear in your Discord server (they are
   registered as guild commands when the bot connects), and a disposable test
   case.

The shipped file is disabled and contains no credentials or Discord IDs. It is
installed only when absent; an existing file is never merged or rewritten. Text,
fields, colours, button labels, presence and channel IDs are all configurable.
The file is read at startup only, so every change, including the token, needs a
server restart. `/discord reload` reloads `links.yml` (the `/discord` invite
link), not the bot. Set `token-environment-variable` to `""` to disable the
environment fallback. Files from older versions without a `token` key keep the
environment-variable behavior.

## Linking

Minecraft `/discord` retains the invite link. `/discord link` creates a private
five-letter random code valid for five minutes by default (`link-expiry-seconds`).
Click the chat message to copy only the code; the visible code can also be typed
on clients without clipboard support. Discord `/link code:ABCDE` completes the link immediately,
without a second Minecraft command. Codes accept upper- or lowercase letters.
The player may be offline when redeeming; online players receive a success
notification showing the Discord username. Asking for a new code invalidates
the previous one.
`/discord unlink` shows a short clickable `[Unlink Discord account]` confirmation.
Clicking executes the confirmation; its one-time token is carried by the click
action instead of printed in chat. The button expires after 60 seconds and is
bound to the requesting player. It can be clicked immediately after requesting
it. Unlink applies a five-minute cooldown to both identities (`unlink-cooldown-seconds`).
Permission: `shotzokcore.discord.link` (default true).

Codes are stored only as SHA-256 digests, cannot be reused, and expire on restart.
Both identities are unique in SQLite. Code consumption, link creation and audit
commit together. Colliding generated codes retry without replacing another
player's code. Redemption attempts, including failed guesses, are limited to one
per Discord account per minute and 30 total per rolling minute. These attempt
limits persist across restarts. Linking never grants Minecraft permissions,
Money or Keys. Optional mapped Discord roles follow existing LuckPerms permissions
as described below. Unlink and financial confirmations remain separate.

## Discord commands

| Command | Result |
| --- | --- |
| `/profile me` | Own linked Minecraft profile |
| `/profile player player:<name>` | Known player's public profile |
| `/profile user user:<user>` | Linked Discord user's public profile |
| `/balance [player] [user]` | Existing public Money/bank balance; omitted target means self |
| `/keys [player] [user]` | Existing public ExcellentEconomy Keys balance |
| `/server` | Playability, visible player count, address and Minecraft version |
| `/online` | Paginated visible online players |
| `/top category:<category>` | Existing Money, Keys, kills, deaths or playtime board |
| `/events` | Existing event name, phase and participant count |
| `/auction [search]` | Public, read-only Auction House listings with search and pagination |
| `/watch add search:<query>` | Save up to three Auction House searches for private new-listing alerts |
| `/watch list`, `/watch remove id:<id>` | View and remove own saved searches |
| `/notifications show`, `/notifications set category:<category> enabled:<bool>` | Manage watch, event and report-update DMs |
| `/link code:<code>` | Redeem the code from Minecraft `/discord link` |
| `/staff` | Private staff dashboard for open reports, bugs and dupe cases |
| `/case type:<report\|bug\|dupe> id:<id>` | Privately open one staff case (see [Staff cases](#staff-cases-and-delivery)) |
| `/analytics [period] [player]` | Private staff analytics with seven pages and period/refresh buttons (registered only when Analytics is enabled) |
| `/myreports` | Private list of own submissions and statuses |
| `/help` | Linking instructions and command overview |
| `/unlink` | Private Minecraft unlink instructions |
| Apps → Report message | Open a private reason form for the selected guild message |

There is deliberately no Discord `/challenges`. Money and Keys are public; this
does not change Minecraft command permissions. Balance is bank Money, not the
sum of physical cash in containers. Missing services display unavailable instead
of an invented zero. Profile values cache for up to 30 seconds; online visibility
is checked on each response. Offline stats use bounded JSON reads on a worker.
Leaderboards reuse existing asynchronous caches; cold caches may need refreshing
after loading. Vanished staff are excluded from online lists/counts and their
profiles do not reveal that they are online.

Refresh/pagination buttons are actor-bound and expire after five minutes. Link
answers, `/myreports` and `/staff` are ephemeral. Profiles never publish IPs, homes,
coordinates or staff notes.

`/auction` reuses the Auction House search parser, bounded search worker and
exact known-seller lookup (case-insensitive, including offline and Bedrock names), plus the
listing index, sorted newest first. Each page reloads authoritative listing rows,
checks active state, revision, listing expiry, item integrity and gear expiry on
the Minecraft main thread before projecting plain text. It shows item, quantity,
price, seller and time remaining. Buttons refresh or page the results; purchases
remain in Minecraft `/ah`. If a listing sells while loading, it is omitted and
the next refresh corrects the page count. No inventory, buyer identity or escrow
bytes are exposed. Empty results differ from unavailable storage.

The default auction embed has five offers per page (`auction-page-size`), each
in its own full-width field: item/quantity heading, bold price, seller and compact
remaining time. Search context is in the header; the standard footer carries page
numbers. Empty pages explain how to search again or list an item in-game.
`embeds.auction.listing` and `embeds.auction.empty` own the field templates;
`labels.auction-time-{days,hours,minutes,soon}` controls compact durations. Dynamic
item/seller/search text is escaped while configured Markdown remains formatted.
Fields share Discord's character budget so one long item name cannot consume the
whole page. A `discord.yml` from an older version without these keys keeps the
older plain-text layout and uses `page-size` for auctions; add the keys yourself
to switch, because startup never merges them in.

### Watches and personal alerts

`/watch add` validates the query through the same public Auction House search and
starts after the newest existing listing. Every sync pass checks a bounded batch
of watches against fresh, validated public pages. New matching listings are sent
in small private digests, oldest first; a watch cursor advances only after Discord
accepts the DM. Each linked account may keep three searches. DMs can be disabled
with `/notifications set category:watch enabled:false`; removing a watch deletes
its saved cursor. A user with closed DMs will not lose the cursor, so the alert
will be retried. The scan refuses to advance if a query spans more than 300
new results in one pass, avoiding a silent skip. It does not expose escrow or
purchase actions. An unlink stops all private alerts until the account is linked
again.

Event DMs are opt-in (`category:events`, off by default) and announce transitions
to joining, ready and live. The first observed event state after bot startup is
only a baseline, so a restart does not repeat an old announcement. Report-update
DMs are on by default for linked reporters and contain only the case ID and
status, never staff notes. The first scan of a pre-existing report is a baseline.
These event and case notifications are best effort; Discord DM failures do not
change event or case state. Bot, preferences and watch data live in the existing
Discord SQLite store.

### Report a Discord message

Right-click a message in the configured guild, choose Apps → Report message,
and enter a reason. The reporter must have a current Minecraft link. Bot authors
and self-reports are rejected. The report saves locally before acknowledgement,
with a bounded text/attachment-name snapshot and the Discord author, channel,
message and guild IDs. It appears as an ordinary report in `/staff`, `/case`,
`/myreports` and the staff case channel if configured. Staff can use the jump URL
while the source message remains accessible; the snapshot still exists if it is
edited or removed. The Discord author need not be linked to Minecraft. Staff
review and status changes use the existing revision checks. Repeating the same
message or submitting within the report cooldown is blocked. Submission does
not delete the Discord message or automatically punish its author. The private
staff case channel may contain reported message text, so keep its access narrow.

`features.auction-watchlists`, `event-alerts`, `personal-notifications` and
`message-reports` are startup-only toggles (all `true` by default). Their texts
live in `commands`, `labels` and `messages`. A `discord.yml` that lacks these
keys uses code-level defaults and is never rewritten; to customize or disable a
feature, add the key to your `discord.yml` and restart. The in-game report menu
reads the optional `reports.yml` keys `discord-message.category`,
`discord-message.target-prefix` and `discord-message.channel-label`, each with a
code-level fallback.

## LuckPerms role sync

`staff-role-ids` is the Discord staff access allowlist. Add quoted role IDs, for
example `staff-role-ids: ["123456789012345678"]`. Multiple roles are allowed.
This does not assign those roles; case access also requires the linked Minecraft
account's native staff permissions.

Optional `role-sync` assigns and removes selected Discord roles from linked
accounts based on their **effective LuckPerms permissions**. Configure this in
`discord.yml`, substituting your own permission and role ID:

```yaml
role-sync:
  enabled: true
  interval-seconds: 60
  mappings:
    survival-plus:
      permission: "group.survival-plus"
      role-id: "YOUR_SURVIVAL_PLUS_ROLE_ID"
```

`group.survival-plus` is an example; use the real LuckPerms group node or a dedicated
permission on that group. Add more named mappings for other ranks. A role ID must
appear only once. Blank role IDs are inactive. Defaults leave sync disabled and
all IDs blank. Restart after configuration changes. The bot needs **Manage Roles**
and its highest role must sit above every mapped role; managed/integration roles
and `@everyone` cannot be mapped. No privileged Members intent is required.

Sync is one-way: Discord never changes LuckPerms. It loads linked Minecraft users
asynchronously, audits temporary nodes and evaluates inherited/negated permissions
in the server's static context. It also handles players offline in Minecraft.
Expiry or removal of a temporary rank removes its Discord role on the next pass;
link/unlink requests an early pass. Passes are serialized and normally start each
60 seconds, but large link lists and Discord rate limits can delay completion.
If the bot or Minecraft is offline, removal waits for reconnection.

Mapped roles are controlled by the bot even if manually assigned. Other roles are
untouched. A durable managed-role ledger records grant intent before requesting
Discord, so uncertain grants, unlinking and restarts can still be cleaned up.
Removing a mapping while sync remains enabled removes its tracked roles. Turning
sync off pauses all role changes; it does not remove roles. LuckPerms failures do
not count as absent permissions: existing roles are retained and retried. Discord
permission/hierarchy failures also retry and produce a throttled log warning.
Do not map a staff role unless that automatic staff assignment is intended.

## Staff cases and delivery

Per type, `enabled: true` plus a nonempty channel selects bot delivery. An empty
case channel retains that type's original webhook. Bot delivery stays selected
during a disconnect or missing token, avoiding a competing webhook fallback.
Local report files and Money SQLite cases remain authoritative.

Successful delivery records the message ID and revision. Changes edit that
message; a later edit that confirms deletion recreates it. Failed sends/edits
remain unacknowledged. Reports/bugs reconcile from saved files. Cash notification
revisions plus a bounded rotating historical scan include cases acknowledged by
old webhooks. Channel failures are independent, and JDA handles rate limits.
Delivery is at least once: a crash after Discord accepts a new message but before
the local message-ID write can leave a duplicate message.

`/staff` opens a private category menu. Reports and bugs show nonclosed cases;
dupes include both open and investigating cases. Each page has buttons to open a
case and navigate/refresh. Category reads and opening cases re-fetch Discord role
membership and re-check native permissions. Sessions belong to the staff member
who opened them and expire after five minutes. An unauthorized refresh clears the
old case view. The home menu contains no case data.

`/case type:<report|bug|dupe> id:<id>` privately opens a case. Embeds show readable
player names, status, staff, category/detection, evidence and relevant cash hold
and value. Buttons offer claim, investigate, note, resolve, reject, recent history
and refresh. Cash release/reissue require a reason, an exact known recipient for
reissue, and a separate expiring confirmation showing the proposed action.

Every staff read/action requires the configured guild, a current configured
Discord staff role, a confirmed Minecraft link and native LuckPerms permission:

- Reports/bugs: `shotzokcore.reports.staff`.
- Dupes: the configured bank review permission.
- Cash resolve/reject/release/reissue: both review and resolve permissions.

Execution fetches current membership and checks LuckPerms in the server's static
context, including again on financial confirmation. Op status alone is not a
Discord authorization path. No arbitrary console commands or implied LiteBans
punishments are exposed.

Buttons carry expected case revisions. Changed cases reject stale mutations.
Reports save by atomic replacement and increment revisions. Cash review compares
revisions inside the existing serialized Money transaction. Financial actions
use the original durable resolution service and operation UUID; confirmations
are consumed before async work. Resolving/rejecting a case does not release cash.
Unconfirmed financial results require checking case history before another try.

Report history and cash evidence retain actor identity. The private Discord audit
records Minecraft UUID, Discord ID, action and case. Existing monetary durability,
backing and claims remain unchanged. Already-open Minecraft menus may need
reopening to display an external update.

## Update reviews

`channels.reviews` has a code default of `""` and is not in the shipped
`discord.yml`; add it under `channels` to post player reviews of the update
book (`/whatsnew review`). It may be a public text or announcement channel; the
bot needs View Channel, Send Messages and Embed Links. Reviews are saved locally
in `data/update-reviews/` first and posted oldest first, at most 10 per sync,
as an embed whose texts and colours live in `update-book.yml` under
`reviews.discord`. Player text is escaped and mentions are disabled. A review
is marked delivered only after Discord confirmed the message; failures retry on
the next sync, and the `review:<id>` delivery record prevents double posts.
Empty keeps reviews local (staff read them with `/whatsnew reviews`).

## Staff analytics

`channels.analytics` has a code default of `""` and is not in the shipped
`discord.yml`; add a **staff-only** text or announcement channel ID under
`channels` (restart) to receive the daily and weekly analytics reports. The
guard that protects case channels applies: if `@everyone` can view the channel
nothing is posted and the report stays due (the usual "waiting to retry"
warning names private staff visibility). Schedule, catch-up window, texts and
colours live in `analytics.yml`; a report is recorded as sent only after
Discord confirmed it and the `analytics:<period>` delivery record prevents a
second post. `/analytics [period] [player]` is ephemeral and needs a staff
role, a linked account and `shotzokcore.analytics.view` in LuckPerms, exactly
like `/staff`. Discord viewers never see a vanished player as online. The
daily and weekly embeds include most-used features, completed activity, menu
and command interest, MSPT, ping and data coverage when detailed history exists.
Their extra fields are configured by `analytics.yml` `dashboard.report-fields`;
set it to `[]` to hide them, then use `/analytics reload`. The
health page shows network latency (mean ping, p95, high-ping minutes, exits
near high ping, and the previous period) next to MSPT, and the analytics alerts
include a `ping` alert for a rising p95; both keep the renderer's embed limits.
See the Analytics section of `SHOTZOKCORE.md`.

## Presence and status announcements

The bot's Discord status and custom-status text follow the server state. The
texts are `presence.<state>` in `discord.yml`; the defaults are shown here.

- Playable: online, `play.example.com` (`presence.playable`; set your own address).
- Maintenance (the built-in maintenance mode): do not disturb, `Server is in maintenance`.
- Startup: idle, `Server starting...`, until the server-load event.
- Planned restart: idle, `Server restarting...`.

Set `channels.status` to a text or announcement channel in the configured guild.
It may be public. The bot needs View Channel, Send Messages and Embed Links.
A fresh embed is posted for each actual state change:

| Event | Default colour |
| --- | --- |
| Startup ready / maintenance off | Green |
| Maintenance on (including startup in maintenance) | Blue |
| Planned restart | Yellow |
| Normal shutdown | Red |

Startup waits for the server-load event before advertising availability.
Maintenance commands and accepted reloads notify the bot immediately; repeating
the same setting or changing player counts does not post another embed.
`status.<state>` configures titles, descriptions and colours; `embeds.status`
configures the layout. A `discord.yml` from an older version without these keys
falls back to its existing server embed template with the default state
colours; the file is not rewritten.

Run `/discord bot restarting` before a restart that is triggered from outside
Minecraft (for example a hosting panel's scheduled restart). A normal `/restart`
is detected automatically. During normal shutdown, the bot waits up to three
seconds to confirm its red or yellow announcement before disconnecting, without
posting a second yellow message for an already-announced restart. A plain
`stop` cannot be told apart from a permanent shutdown unless the restart marker
was set first. `/discord bot normal` clears a cancelled restart;
`/discord bot status` inspects connectivity. These require
`shotzokcore.discord.admin` (default op) and announce state only; they do not
restart Minecraft.

Status delivery uses a separate ordered queue and retries failed sends at the
configured sync interval. At most 32 events wait in memory; overflow keeps the
newest state and warns when skipping an intermediate event. Shutdown prioritizes
its final state over stale unsent events. Pending events do not survive a crash;
startup posts the current state again. A forced kill, network outage or shutdown
deadline can prevent a final announcement. This is not an external uptime monitor.
Announcement messages are posted in the channel, not automatically crossposted
to servers following it. Staff case messages keep their existing edit-in-place
behaviour and private-channel checks.

## Storage and verification

`plugins/ShotzokCore/data/discord/discord.db` and WAL hold links, cooldowns, message
IDs, managed-role intent and audit. A process lock and one bounded SQLite worker protect this store;
it uses WAL and FULL synchronization. Back up the entire plugin data directory
while stopped, including Money and reports. Do not restore cash/playerdata or
case state independently to undo an already completed financial action.

Tests cover link exclusivity, expiry, replay, restart and cooldown; revoked staff
roles/permissions; actor-bound confirmations; stale report/cash revisions; embed
limits and mention escaping; failed delivery, message reuse and deleted-message
replacement. A real Discord application/guild is still required for OAuth,
channel permissions, actual presence/modal timing and visual acceptance.

References: [JDA interactions](https://jda.wiki/using-jda/interactions/),
[Discord Gateway](https://docs.discord.com/developers/events/gateway),
[Discord presence](https://docs.discord.com/developers/events/gateway-events#update-presence),
[LuckPerms API](https://luckperms.net/wiki/Developer-API-Usage),
[JDA guild role operations](https://docs.jda.wiki/net/dv8tion/jda/api/entities/Guild.html).
