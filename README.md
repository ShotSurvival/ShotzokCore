# ShotzokCore

[![Build](https://github.com/ShotSurvival/ShotzokCore/actions/workflows/build.yml/badge.svg)](https://github.com/ShotSurvival/ShotzokCore/actions/workflows/build.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

ShotzokCore is the custom Paper plugin that ran the ShotSurvival Minecraft server. It is a single plugin made of about 30 internal modules: navigation, menus, settings, travel, an internal Money economy with selling, an Auction House and bounties, Keys rewards, sell-earnings Challenges, reusable event presets, staff tools, reporting, and server integrations.

Target server: Paper `26.1` to `26.3`, or a Paper fork such as Purpur. For Minecraft 1.21.11, use ShotzokCore 1.0.1, the last release for that version.

> **Status:** ShotSurvival closed on 25 October 2026. ShotzokCore is no longer running in production and is published here as open source under the GPL-3.0-or-later. It is provided as-is; issues and pull requests are welcome, but there is no support commitment. See [CONTRIBUTING.md](CONTRIBUTING.md).

The plugin was written for one server. Since 1.0.1 the shipped configs use neutral placeholders ("Your Server", `example.com` links) instead of ShotSurvival's name and links, but the ranks, prices, rewards and menus are still the ones ShotSurvival used. Everything players see is configurable YAML, so set your server name and links first, then adjust the rest.

## What Is Included

Major player systems:

- `/menu`, `/guide`/`/help`, `/ranks`, `/creator`, profiles, rules, and server links
- receipt-backed sell-earnings Challenges and leaderboards
- homes, spawn, TPA/TPAHere, safe RTP portals, and regional double jump with rank boost tiers
- keyshop, Advancement/Challenge Key rewards, PvP kill rewards, settings, and scoreboard lines
- secure `/sell` escrow, exact-cent Money, `/pay`, a bank with physical cash, a Money Shop, an Auction House and bounties
- packet-only item worth lines and underground anti-ESP (both need PacketEvents)
- independent per-account AFK/passive Key rewards
- `/report` and `/bug` with local storage, staff review, optional Discord webhooks, and persistent staff vanish
- a "What's new" update book (`/whatsnew`) with player reviews

Major staff systems:

- broadcast, maintenance, moderation (LiteBans-backed mod and helper panels), and a secured admin panel
- WorldEdit/FAWE region creation for AFK areas, RTP portals, and double-jump zones
- report queue, purchase notifications, staff analytics (`/analytics`), and module reload commands
- an optional Discord bot for account linking, staff channels and reports
- complete reusable events with thick temporary worlds, safe inventory swapping, live combat, shrinking borders, eliminations, reconnect grace, and winner commands

## Runtime Requirements

- Paper 26.1, 26.2 or 26.3 (or a fork such as Purpur) on Java 25. Players on older or newer clients can join through ViaVersion and ViaBackwards.
- Every integration below is declared optional in `paper-plugin.yml`, so the server will not refuse to load ShotzokCore without it, but the features that use a missing integration are unavailable or reduced. ShotSurvival always ran with all of them installed, so running without one is largely untested. Install at least LuckPerms and ExcellentEconomy.

| Plugin | What ShotzokCore uses it for |
| --- | --- |
| ExcellentEconomy | The Keys currency (`currency` in `keyshop.yml`, shipped as `keys`). The Keyshop, TPA costs, and AFK, Advancement, Challenge, PvP and Free Keys rewards all pay or charge Keys through it. |
| LuckPerms | Rank lookups for `/checkrank`, profiles and the mod panel, Keyshop rank metadata, and optional Discord role sync. |
| PacketEvents (2.13) | Packet-only worth lines and timed-gear countdowns on items, the Auction House sign input, underground anti-ESP, and the creative-inventory security check. |
| WorldEdit or FastAsyncWorldEdit | Selecting regions for AFK areas, RTP portals and double-jump zones. |
| PlaceholderAPI | ShotzokCore placeholders (for example scoreboard lines) and placeholders in admin-panel text. |
| LiteBans | Punishments and mute status in the mod and helper panels. |
| TAB | Toggling the scoreboard from Settings, when no custom commands are configured. |

**Money and other economy plugins.** ShotzokCore's `$` Money is its own SQLite ledger and is never exposed through Vault. To avoid two competing Money balances, Money refuses to run (balances, `/pay`, `/sell` and the other Money features are unavailable) while any of these is true:

- another plugin registers a Vault `Economy` provider (for example an EssentialsX economy);
- ExcellentEconomy has any currency other than exactly one with ID `keys`, or its Vault integration is enabled;
- another plugin owns the `/money` command.

The reason and the fix are logged. See the Money sections of [docs/SHOTZOKCORE.md](docs/SHOTZOKCORE.md).

## Install On A Server

1. Download `ShotzokCore-<version>.jar` from the [latest release](https://github.com/ShotSurvival/ShotzokCore/releases/latest), or build it yourself (see below).
2. Stop the server, put the JAR in its `plugins/` folder, and install the integrations you want from the table above.
3. Start the server. ShotzokCore creates its config files and data under `plugins/ShotzokCore/`.
4. Stop the server, edit the YAML files (branding, links, ranks, prices, permissions), and start it again. For later YAML-only edits most modules have a reload command; see the [lifecycle matrix](docs/CONFIG-RELEASE-DEPLOYMENT.md#lifecycle-matrix).
5. Optional features stay off until you configure them: the Discord bot (`discord.yml`, see [docs/DISCORD.md](docs/DISCORD.md)), report and bug webhooks (environment variables `SHOTSURVIVAL_REPORT_WEBHOOK` and `SHOTSURVIVAL_BUG_WEBHOOK`, see [docs/CONFIG-SECURITY-DEPLOYMENT.md](docs/CONFIG-SECURITY-DEPLOYMENT.md)), and the update book (`update-book.yml`).

Restart the server after replacing the JAR. Do not use `/reload`, PlugMan or another plugin hot-unload tool.

## Repository Layout

| Path | Purpose |
| --- | --- |
| `shotzok-core/` | The Gradle plugin module: all Java sources, resources and tests |
| `shotzok-core/src/main/java/` | Plugin source, separated by feature package |
| `shotzok-core/src/main/resources/` | Default YAML configs and `paper-plugin.yml` |
| `shotzok-core/src/test/` | Unit and policy tests, including the config release gate |
| `production-configs/` | The 40 reviewed owner configs. Each one that is also bundled must be byte-identical to its copy in `src/main/resources/`; tests check this |
| `docs/` | Operator and developer documentation (see below) |
| `tools/` | Helper scripts for building the config package and smoke testing |
| `test-server/` | Launch scripts for a local test server. The server jar, plugins and worlds are not included; see `test-server/README-LOCAL.txt` |

## Build And Test

Requirements:

- Gradle available as `gradle`. There is no Gradle wrapper.
- A JDK 25 installation. The build uses a Gradle Java 25 toolchain, so Gradle must be able to find a JDK 25 even if Gradle itself runs on another Java.
- No Minecraft server or plugin jars: every build dependency comes from Maven repositories.

From the repository root:

```bash
gradle :shotzok-core:clean :shotzok-core:test :shotzok-core:build
```

The resulting JAR is:

```text
shotzok-core/build/libs/shotzok-core-<version>.jar
```

Run only the tests with:

```bash
gradle :shotzok-core:test
```

Keep LF line endings (`.gitattributes` enforces them on checkout). The config tests hash raw bytes, so a CRLF checkout fails them.

## Deploy To The Local Test Server

`test-server/` holds only launch scripts. Set it up first as described in [test-server/README-LOCAL.txt](test-server/README-LOCAL.txt). Then stop the server completely; never overwrite a JAR while the server has it loaded.

PowerShell:

```powershell
New-Item -ItemType Directory -Force "test-server/plugins" | Out-Null
Copy-Item -Path "shotzok-core/build/libs/shotzok-core-*.jar" -Destination "test-server/plugins/ShotzokCore.jar" -Force
Set-Location "test-server"
.\start-server.ps1
```

Bash (the launch scripts themselves are for Windows):

```bash
mkdir -p test-server/plugins
cp shotzok-core/build/libs/shotzok-core-*.jar test-server/plugins/ShotzokCore.jar
```

Join at `localhost:25565`. Shut the server down with the normal `stop` command so cached progression is flushed.

## Configuration

Bundled defaults live in:

```text
shotzok-core/src/main/resources/
```

A running server keeps its live files in `plugins/ShotzokCore/` (for the local test server, `test-server/plugins/ShotzokCore/`). A new JAR does not replace an existing live file.

Each major feature has its own YAML file. Startup migration adds required safe defaults while preserving owner-managed collections such as menu entries, shop products, rewards, and report categories; an entry you delete is not restored. Backups are written before known migrations.

After a YAML-only edit, use the relevant module reload command when one exists. Restart the server after replacing the JAR, adding commands, changing dependencies, or changing Java logic. Do not use `/reload` or plugin hot-unload tools.

## Documentation

- [Detailed ShotzokCore guide](docs/SHOTZOKCORE.md) - architecture, commands, configuration, permissions, storage, security, feature behavior, testing, and troubleshooting
- [Feature overview](docs/SHOTZOKCORE-FEATURES.md) - what each feature does from a player's and staff member's point of view
- [Config design language](docs/CONFIG-DESIGN.md) - the rules for owner configuration: file grammar, text/colour rules, message and sound shapes, empty-value semantics, and owner-managed protected roots
- [Config release deployment](docs/CONFIG-RELEASE-DEPLOYMENT.md) - installing the reviewed owner-config package, plus the reload-versus-restart lifecycle matrix
- [Staff and security config deployment](docs/CONFIG-SECURITY-DEPLOYMENT.md) - Discord bot, moderation, the admin-panel private auth migration, and report/bug webhook secrets
- [Bank and cash operations](docs/BANK-CASH.md) and [Discord bot](docs/DISCORD.md)
- [Local test-server guide](test-server/README-LOCAL.txt) - setup, startup, deployment, smoke tests, and local-only files
- [Changelog](CHANGELOG.md) and [contributing guide](CONTRIBUTING.md)

## Security And Repository Hygiene

Never commit or share:

- player data or LuckPerms data from a real server
- `data/alt-ip.key` or alt-group records
- report/bug records containing player-submitted content
- Discord bot tokens, webhook URLs or their environment values
- admin keys, server logs, backups, or private config dumps
- `data/private/admin-auth.yml` and its private migration backups

Back up the complete `plugins/ShotzokCore/data/` directory together. Older installations may still contain the retired `alt-groups.yml` and `alt-ip.key` files; they are kept for history and rollback, and personal rewards no longer read them.

To report a security problem, see [Reporting security issues](CONTRIBUTING.md#reporting-security-issues).

## License

ShotzokCore is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. See [LICENSE](LICENSE) for the full text.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.

Copyright (C) 2026 NoaxH and ShotzokCore contributors.

[NOTICE](NOTICE) adds the terms that section 7 of the GPL allows:

- **Keep the credits.** Copyright notices, author credits and the NOTICE file must stay intact in every copy and fork.
- **No false attribution.** Modified versions must be marked as modified and must not be passed off as the original or as made by its authors.
- **No trademark rights.** The Shotzok, ShotSurvival and ShotzokCore names and logos are not licensed.

In plain terms: you may run it on any server, including a commercial one, change it, fork it privately or publicly, and share it. If you distribute it, including a modified version, you must keep it under the GPL and provide its source code.

Contributions are accepted under the same terms, with a sign-off under the [Developer Certificate of Origin](DCO); see [CONTRIBUTING.md](CONTRIBUTING.md).

The built plugin JAR bundles third-party libraries under their own GPL-compatible licenses: JDA, Jackson, OkHttp, Okio, nv-websocket-client, the Kotlin standard library, Apache Commons Collections and sqlite-jdbc are Apache-2.0, Trove (a JDA dependency) is LGPL-2.1, and two small parsers inside Jackson are MIT. [NOTICE](NOTICE) lists them all. The Paper, PlaceholderAPI, WorldEdit, PacketEvents, LuckPerms and LiteBans APIs are used at compile time only and are not redistributed. Minecraft is a trademark of Mojang Synergies AB; this project is not affiliated with or endorsed by Mojang or Microsoft.
