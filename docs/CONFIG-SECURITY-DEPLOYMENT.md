# Staff and security config deployment

This runbook covers the parts of ShotzokCore that hold secrets or grant staff
power: the Discord bot, the LiteBans-backed mod and helper panels, cash review
alerts, the Admin Panel's private authentication, and the report/bug webhooks.
Secrets (bot tokens, webhook URLs, admin credentials) never belong in a shared
config file, a commit or a log.

## Discord bot

The optional bot accepts `token` in the server's private `discord.yml`, with
`SHOTSURVIVAL_DISCORD_TOKEN` as the optional fallback when the YAML token is blank.
It uses one guild, private staff channels and explicit staff-role IDs.
Each action also checks the linked
Minecraft account's LuckPerms permissions, including both review and resolve
for financial cash actions. Linking redeems the private five-letter code issued
in Minecraft directly in Discord; single-use codes and persistent attempt limits
protect that flow. Linking alone never grants staff access. Optional one-way
LuckPerms role sync needs Manage Roles and a bot role above mapped roles. Mapping
a staff role must be an explicit owner decision; the default Survival+ mapping
has an empty role ID and sync is disabled. Missing LuckPerms does not revoke roles;
temporary permission expiry, unlink and removed mappings reconcile using the
durable managed-role ledger while sync is enabled. See
[Discord setup and verification](DISCORD.md).

A configured bot channel replaces that type's webhook even while disconnected.
The disabled default preserves existing webhooks. Back up `data/discord` with
the complete plugin data while stopped. A test server and a live server must
use separate bot applications. Never store the token in public configuration.

## ModPanel and LiteBans

Install LiteBans on the same Paper server while it is stopped; the ShotzokCore
jar contains only the integration, not LiteBans itself. Back up both plugin data
folders before replacing jars/configs. Keep LiteBans template names and ordering
intact. Manual punishments execute as the staff player and require their native
LiteBans permissions in addition to ModPanel permissions. In particular, grant
the intended `litebans.group.*` template permissions rather than bypassing
checks by running all actions as console.

Review the GUI/messages changes in `mod-panel.yml` separately from owner freeze
policy, sign rules and command lists. Changing a jar alone preserves existing
button labels/lore. Reload LiteBans first after a template edit, wait for success,
then `/modpanel reload` before reopening menus. A file change invalidates open
preset confirmations. Test a disposable account with restricted staff rights;
check actual duration, moderator attribution and success in LiteBans history.
Never interpret command dispatch acceptance as a confirmed punishment.

The shipped `mod-panel.yml` sign moderation refers to two LiteBans templates by
name, `Inappropriate-Content` and `Prohibited-Reference`. If your LiteBans
`templates.yml` does not define a referenced template, the matching sign text is
still blocked but no punishment is sent. Either add the templates to LiteBans or
change the names in `mod-panel.yml` before going live.

## Cash review alerts

`bank.yml` adds `SHOTSURVIVAL_DUPE_WEBHOOK`, resolved from the process environment
by the shared HTTPS dispatcher. Restart after changing the environment. Never
paste the endpoint into public configs, logs or commits. Local case evidence
persists independently of outbound delivery. Verify an alert against a controlled
test case before rollout; durable acknowledgements are at least once, so a crash
may repeat an alert. Grant `shotzokcore.dupe.resolve` only to staff authorized to
release frozen claims or select a recipient for backed replacements. See
[Bank and Cash operations](BANK-CASH.md) for the review/recovery procedure.

The reviewed `webhook.embed` includes case status, cash value/hold, player
usernames, assigned staff, readable evidence and the latest update. Send it to a
staff review channel. All labels, fields and status colours are configurable;
omitting/disabling that section retains the old plain-text template. Dynamic
values are escaped, mentions disabled and payloads bounded. Embed requests use
Discord `wait=true`, so only a successful confirmed response acknowledges a case
revision. The endpoint stays exclusively in the existing process environment.

## Admin Panel and Reports templates

The rest of this runbook applies to the reviewed `admin-panel.yml` and
`reports.yml` templates. The public templates deliberately contain no private
identities, credentials, reset requests, salts, hashes, one-time codes, or
literal webhook URLs. On an installation that started with an older
`admin-panel.yml`, which kept staff identities and credentials in the public
file, follow the migration below before replacing it.

### Before replacing either file

1. Stop normal configuration editing and create a recoverable backup of the
   complete ShotzokCore plugin data directory.
2. Keep the existing files in place until each prerequisite below has been
   verified.
3. Abort and restore the backup if strict validation, private persistence,
   permissions, authentication, or webhook delivery cannot be verified.

### Admin Panel migration

1. Start the new ShotzokCore JAR once with the existing legacy
   `admin-panel.yml` still in place. Current JARs include the migration that
   moves admin authentication into a private file.
2. Verify that `data/private/admin-auth.yml` was created and can be strictly
   read back by the plugin.
3. Verify that the private directory and file have restricted operating-system
   permissions. If the platform reports that permissions are unsupported or
   could not be applied, stop and correct access manually.
4. Verify that an authorized staff account can authenticate and that an
   unauthorized account remains denied. Do not copy, log, or share any
   one-time credential during this check.
5. Verify that the legacy public auth paths were removed only after the private
   write, readback, and restricted backup succeeded.
6. Only after all checks pass, replace the public `admin-panel.yml` with the
   reviewed canonical template and run `/adminpanel reload`.

If private state is missing, conflicting, unreadable, or has unsafe
permissions, leave the legacy public file in place and restore the backup. Do
not recreate identities or credentials by hand in the public template.

`/adminpanel reload` is all-or-nothing. The whole `admin-panel.yml` is
validated before the private store is touched, and the private store and the
public config are only swapped in together. A rejected reload answers
`auth-storage-failed` and keeps the previous working state; if the panel was
already locked (for example startup rejected the file) it stays locked until a
valid file is reloaded or the server restarts. While locked no admin key is
generated. After a rejected reload, fix the file and reload again; do not
restart hoping to clear it.

A full wipe (`/adminwipe` or the Data menu's full scope) resets the Keyshop
currency from `keyshop.yml`, not `admin-wipe.currency`, which is now ignored
(a one-time console warning appears when it differs). A wipe whose Keys reset
failed is logged as `player-data-reset-partial`; reset that player's Keys by
hand.

### Reports webhooks

1. Configure these two secrets in your hosting panel (for example Pterodactyl)
   or the server process environment:
   `SHOTSURVIVAL_REPORT_WEBHOOK` and `SHOTSURVIVAL_BUG_WEBHOOK`.
2. Restart the process so both environment variables are visible to Java.
3. Replace `reports.yml` with the reviewed canonical template and run
   `/reports reload`.
4. Submit one report and one bug through the normal player flows. Verify local
   persistence and outbound delivery without printing, echoing, or logging the
   resolved URLs.
5. If either delivery fails, restore the previous public config and host
   environment together. Local submissions remain authoritative, but rollout
   is not complete until both endpoints are verified.

The environment value takes precedence over the optional literal fallback.
The reviewed template keeps that fallback blank so webhook secrets never enter
Git, the plugin JAR, or config review output.

## Helper-panel rollout

`/helperpanel [player]` is configured by the protected `helper-panel` block in
`mod-panel.yml`. On an older live file, back it up and add only that new block.
Its absence disables the feature. Keep all other owner edits. `/modpanel reload`
applies the GUI configuration; registering the command needs a normal plugin
startup with the new jar. Do not hot reload the jar.

The default entry permission is `shotzokcore.reports.staff`, the same one that
gives access to `/reports`. Every action also checks native LiteBans
permissions; no `shotzokcore.modpanel.*` grants are needed. If you filter
commands with a plugin such as CommandWhitelist, allow `helperpanel` for the
helper group. This feature does not edit LuckPerms, LiteBans or a command
whitelist.

Unmute runs as the staff player and preserves LiteBans own-only restrictions.
The status card checks account mutes across all scopes, excludes IP mutes and
grants no removal rights. Preset duration text is the configured value; native
LiteBans duration limits may reduce it. If your helper group has a named
LiteBans duration limit, check that the group also holds the permission that
activates it, otherwise the limit does not apply.
