# Contributing to ShotzokCore

Thanks for your interest. ShotSurvival, the server this plugin was written for, closed in October 2026, so ShotzokCore is maintained on a best-effort basis. Issues and pull requests are welcome, but reviews may be slow and there is no support commitment.

## Sign your commits (DCO)

This project uses the [Developer Certificate of Origin](DCO) instead of a contributor license agreement. By adding a sign-off to a commit you certify that you wrote the change, or otherwise have the right to submit it, under the project's license.

Add the sign-off with `-s`:

```bash
git commit -s -m "Fix TPA cooldown message"
```

That appends a line like this to the commit message:

```text
Signed-off-by: Your Name <you@example.com>
```

Use the name and email you want on public record. GitHub's `noreply` address works. Every commit in a pull request needs a sign-off, and a check on the pull request fails if one is missing. To fix a pull request after the fact:

```bash
git rebase --signoff main
git push --force-with-lease
```

## License of contributions

Contributions are accepted under the same terms as the project: the GNU General Public License version 3 or later, together with the additional terms in [NOTICE](NOTICE). There is no separate agreement to sign, and your copyright stays with you.

## Build and test

You need a JDK 25 and Gradle (there is no Gradle wrapper; use a system `gradle`, version 9 or later). The build downloads every dependency from Maven repositories; no Minecraft server or plugin jars are needed to build or test.

```bash
gradle :shotzok-core:test
gradle :shotzok-core:build
```

The suite has about 2,600 tests and must stay fully green. The build compiles against the oldest supported Paper API (26.1.2); to check a newer release, run `gradle :shotzok-core:test -PpaperApi=26.3.build.265-stable`. The **Build** check runs the same build on every pull request and attaches the test report when it fails. The plugin JAR ends up in `shotzok-core/build/libs/`. To try it in game, see [test-server/README-LOCAL.txt](test-server/README-LOCAL.txt).

## Before you open a pull request

- **Read the docs for the area you touch.** [docs/SHOTZOKCORE.md](docs/SHOTZOKCORE.md) has one section per subsystem and usually explains *why* the code is shaped the way it is. Some behaviour that looks like a bug is deliberate, such as Keyshop item fingerprints, the Money SQLite pragmas and packet-only lore.
- **Player-facing text belongs in config.** Messages, sounds, GUI slots and lore go in the YAML files, not in Java.
- **Every dialog needs a chest-menu fallback.** Bedrock players (through Geyser) never receive Paper dialogs.
- **Shipped configs are hash-checked by tests.** A config in `production-configs/` and its copy in `shotzok-core/src/main/resources/` must stay byte-identical, so copy one over the other instead of editing both. Changing one means updating its test fixture, the hash in its canonical config test and `docs/CONFIG-RELEASE-MANIFEST.tsv` together. For a purely additive key, prefer excluding the new leaves in the canonical test over rewriting the fixture; `C2EconomyCanonicalConfigTest` shows both patterns. See [docs/CONFIG-DESIGN.md](docs/CONFIG-DESIGN.md) and [docs/CONFIG-RELEASE-DEPLOYMENT.md](docs/CONFIG-RELEASE-DEPLOYMENT.md).
- **Existing servers keep their own config files.** A new key is not added to a live file automatically, so give it a code-level default. Never restore a section an owner deleted.
- **Use LF line endings.** The config tests hash raw bytes, so a CRLF checkout fails them. Fix the line endings rather than regenerating hashes.
- **Don't duplicate a rule that already exists.** Use `PlayerNames.valid` for player names and `BedrockClients` to detect Bedrock players.
- **Anything that moves or deletes a player's items must fail closed.**
- **Keep the docs current.** A behaviour change that leaves the docs describing the old behaviour is unfinished.

## Making a release (maintainers)

1. Through a pull request, set `version` in `shotzok-core/build.gradle` to the new version, add a CHANGELOG entry, and optionally add release notes as `.github/release-notes/v<version>.md`.
2. After it is merged, tag that commit on `main` and push the tag:

   ```bash
   git tag -a v1.2.3 -m "ShotzokCore 1.2.3"
   git push origin v1.2.3
   ```

3. The **Release** workflow checks that the tag matches the project version, runs the full build and tests, and publishes a GitHub Release with `ShotzokCore-<version>.jar` and its SHA-256 checksum. Without a notes file it uses GitHub's generated notes.

## Reporting security issues

Please do not open a public issue for a security problem such as an item duplication exploit or an admin-panel bypass. Use GitHub's private vulnerability reporting on this repository instead (Security tab, then "Report a vulnerability").
