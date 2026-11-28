SHOTZOKCORE LOCAL TEST SERVER
==============================

Purpose
-------
This folder is the home of a local Purpur 1.21.11 server for testing the
ShotzokCore plugin and its integrations. In the repository it contains only the
launch scripts (start-server.ps1, start-server.bat) and this guide. The server
jar, plugin jars, worlds and player data are not included; you add them
yourself, and .gitignore keeps them out of Git.

Address:  localhost:25565
Server:   purpur-1.21.11-2568.jar (the name the launch scripts expect)
Runtime:  Java 21 or newer for ShotzokCore. The original test stack used
          Java 25 because its ExcellentEconomy version required it.


FIRST-TIME SETUP
----------------
1. Download Purpur 1.21.11 build 2568 from https://purpurmc.org and save it in
   this folder as purpur-1.21.11-2568.jar. To use another build, or Paper,
   change the jar name in both launch scripts.
2. Create a plugins/ folder here and add the integrations you want (see
   INTEGRATIONS below). Install at least LuckPerms and ExcellentEconomy.
3. Build ShotzokCore and copy it to plugins/ShotzokCore.jar (see BUILD AND
   INSTALL SHOTZOKCORE below).
4. Start the server once. It stops and asks you to accept the Minecraft EULA:
   read https://aka.ms/MinecraftEULA and set eula=true in eula.txt.
5. Start it again. Purpur generates the worlds and its own config files, and
   ShotzokCore creates plugins/ShotzokCore/.
6. Give yourself operator rights from the server console:

     op <your name>


START AND STOP
--------------
From this directory:

  PowerShell: .\start-server.ps1
  Batch:      start-server.bat

Both scripts look for a JDK 25 in C:\Program Files\Java\jdk-25 and in the
Eclipse Adoptium folder, then fall back to the java on your PATH. Edit them if
your Java is elsewhere. On Linux or macOS, run the equivalent command yourself:

  java -Xms1G -Xmx2G -jar purpur-1.21.11-2568.jar --nogui

Wait for Purpur's "Done" line before joining. Stop the server with:

  stop

Always use a normal stop when possible. ShotzokCore flushes cached player
progress and pending atomic saves during shutdown.


BUILD AND INSTALL SHOTZOKCORE
-----------------------------
Run these commands from the repository root:

  gradle :shotzok-core:clean :shotzok-core:test :shotzok-core:build

The output JAR is:

  shotzok-core/build/libs/shotzok-core-1.0.0.jar

With the server fully stopped, copy it to:

  test-server/plugins/ShotzokCore.jar

PowerShell:

  New-Item -ItemType Directory -Force "test-server/plugins" | Out-Null
  Copy-Item -LiteralPath "shotzok-core/build/libs/shotzok-core-1.0.0.jar" -Destination "test-server/plugins/ShotzokCore.jar" -Force

Bash:

  mkdir -p test-server/plugins
  cp shotzok-core/build/libs/shotzok-core-1.0.0.jar test-server/plugins/ShotzokCore.jar

Never overwrite ShotzokCore.jar while Purpur is running. Restart after every JAR
or Java change. Do not use /reload, PlugMan, or another plugin hot-unload tool.


INTEGRATIONS
------------
ShotzokCore uses these plugins when they are installed. All are optional to
load, but the features that need them are unavailable without them (see the
Runtime Requirements section of the repository README):

  LuckPerms
  ExcellentEconomy, with exactly one currency, ID "keys", and its Vault
    integration disabled (otherwise ShotzokCore Money refuses to run).
    It needs the NightCore library plugin.
  PacketEvents 2.13
  FastAsyncWorldEdit (or WorldEdit)
  PlaceholderAPI
  LiteBans (mod and helper panels)
  TAB (scoreboard toggle)

The original ShotSurvival test server also ran these. ShotzokCore does not use
them, so they are only needed to reproduce that setup:

  DeluxeMenus
  ExcellentCrates
  VaultUnlocked (no Economy provider may be registered; see above)
  ViaVersion

Use /plugins after startup to verify that the integrations you installed are
enabled, and check the console for ShotzokCore warnings about missing ones.


USEFUL PLAYER SMOKE TESTS
-------------------------
  /menu
  /settings
  /guide
  /ranks
  /checkrank
  /creator
  /home
  /spawn
  /rtp
  /challenges
  /leaderboards
  /keyshop
  /sell
  /worth
  /ah
  /bounty
  /balance
  /bank
  /profile
  /rules
  /store
  /discord
  /website
  /tpa
  /whatsnew
  /report <player>
  /bug

Check that Back/Escape navigation depends on the entry point: pages opened from
/menu should return there, while pages opened directly should close normally.

The retired commands /level, /alt, /alts and /quest should be unknown.


USEFUL ADMIN TESTS
------------------
  /challenge admin
  /reports
  /afkarea list
  /rtpportal list
  /analytics
  /plugins

Most feature modules expose a dedicated reload command for YAML-only edits.
Command registrations, Java behavior, dependency changes, and JAR replacements
still require a full restart.


FEATURE-SPECIFIC CHECKS
-----------------------
Settings:
  - category labels start white
  - the selected category turns green
  - inactive categories turn grey
  - Back/Escape behaves like the configured close action

Sell-earnings Challenges:
  - /quest and its former aliases are unknown
  - /challenges collector is not an active route
  - only a durable successful /sell receipt advances progress
  - a mixed-material sale credits each matching definition by its own exact cents
  - receipt replay/restart never advances progress twice
  - manual and auto-claim races pay the Key reward exactly once
  - right-click pins one challenge to the scoreboard
  - pinning another challenge replaces the previous pin
  - right-clicking the pinned challenge removes it
  - the pin clears at the daily reset (schedule.timezone and schedule.reset-time
    in challenges.yml; shipped as 02:00 Europe/Brussels)
  - direct Money credits, inventory movement and archived collector files do not count
  - a full player-data reset is not reported successful while a reward claim is pending
  - editing timezone/reset-time live is rejected until a reviewed offline migration

TPA:
  - requester is charged only after an accepted successful teleport
  - the receiver is not charged
  - unsafe destinations show their warning in Accept lore
  - unsafe destinations force confirmation even if normal confirmation is off
  - multiple incoming requests remain independently selectable

AFK rewards:
  - every account has its own countdown and is paid into its own Keys balance
  - accounts sharing an IP are rewarded independently
  - inside an AFK area any account earns the area reward
  - outside AFK areas only accounts with shotzokcore.keyshop.minute-key earn
    the passive reward, and the two are never stacked
  - leaving eligibility or disconnecting resets that account's countdown

Reports:
  - a report/bug is persisted locally before a webhook is attempted
  - /reports can assign, change status, and add staff notes
  - a disabled/unavailable webhook must not lose the local submission

Keyshop and ranks:
  - bought TNT, end crystals, obsidian and golden apples merge into ordinary vanilla stacks
  - customized, enchanted and timed Keyshop gear remains authenticated and does not become vanilla
  - /checkrank shows the active rank, reports permanent ranks, and counts down temporary ranks

Economy GUI sounds:
  - /sell history uses distinct next, previous, refresh and back cues
  - /worth and /prices distinguish next/previous, filter, sort, refresh and back
  - /bounty distinguishes next/previous, selecting a target, filter and refresh
  - inactive page arrows stay silent in all three browsers


LIVE CONFIG AND DATA
--------------------
ShotzokCore creates its files under:

  plugins/ShotzokCore/

Important locations:

  plugins/ShotzokCore/*.yml
  plugins/ShotzokCore/data/
  plugins/ShotzokCore/backups/configs/

These files are created on first start and are yours to edit; a new JAR does
not overwrite them. Keep test data between runs unless a test specifically
needs a clean state, and back up data before destructive migration or recovery
tests.


KEEP PRIVATE
------------
Do not commit or share:

  plugins/ShotzokCore/data/alt-ip.key (older installations only)
  alt-group records
  report/bug records
  Discord bot tokens and webhook URLs
  admin keys and plugins/ShotzokCore/data/private/
  real player or LuckPerms data
  logs, backups, and private configuration dumps

The full technical reference is:

  ../docs/SHOTZOKCORE.md
