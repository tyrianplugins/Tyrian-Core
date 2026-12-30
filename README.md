<div align="center">
<img src=".github/assets/logo.png" alt="Tyrian logo" width="180">

# Tyrian Core

[![Build](https://github.com/tyrianplugins/Tyrian-Core/actions/workflows/build.yml/badge.svg)](https://github.com/tyrianplugins/Tyrian-Core/actions/workflows/build.yml)

**[Download the latest release](https://github.com/tyrianplugins/Tyrian-Core/releases/latest)**

</div>

A Minecraft 1.21.11 server core based on [Purpur](https://github.com/PurpurMC/Purpur) (commit `f57bd86`), with configurable 1.8-style PvP, load control and protection against malicious plugins. Paper, Spigot and Purpur plugins keep working, and `purpur.yml` and the Paper configs stay where they are. Everything new is in `tyrian.yml`.

## Install

You need Java 21. Put the jar from the latest release into your server folder and run:

```
java -Xms4G -Xmx4G -jar tyrian-1.21.11-BUILD.jar --nogui
```

Coming from Paper or Purpur, make a backup and replace the jar. Worlds, plugins and configs are kept.

## Build

Every push to `main` is built, booted once as a test (this accepts the [Minecraft EULA](https://aka.ms/MinecraftEULA)) and, if everything passes, published as a release.

To build locally: JDK 21, then `./gradlew applyAllPatches`, then `./gradlew createMojmapPaperclipJar`. The jar is in `purpur-server/build/libs`.

## What it adds

| Area | Feature | Default |
|---|---|---|
| 1.8 combat | No attack cooldown, sweep hits or 1.9 attack sounds | on |
| | Sword blocking with the real animation, 1.8 damage reduction | on |
| | 1.8 knockback, every value adjustable live with `/tyrian kb` | on |
| | 1.8 weapon damage, Sharpness, armor formula, regeneration, sprint criticals | on |
| | Rod, snowball and egg knockback; no ender pearl cooldown | on |
| | 1.8 Strength potions | off |
| Performance | Idle mobs reuse line-of-sight results | every 3 ticks |
| | Load governor: lowers simulation distance and mob caps above 42 ms per tick, restores them later | on |
| Security | Plugin jars are scanned before any of their code runs | on |
| | Known malware is moved to `plugins/.tyrian-quarantine` | on |
| | Warning when a jar changed but its version did not | on |
| | Op guard: reports (or blocks) plugins that give operator, whichever way they do it | alert |
| | Operator approval: only approved players can be operator, every approval sends an alert | on |
| | Discord webhook alerts | not set |
| Quality of life | Double doors open together, hotbar refill, durability warning, death location | on |
| | Tree feller, fast leaf decay | off |
| Gameplay | Combat tag, soup healing, right-click harvest, player head drops | off |

Combat can be limited to some worlds with `combat.legacy-worlds` and `combat.modern-worlds`.

## Commands and permissions

| Command | Effect |
|---|---|
| `/tyrian status` | Tick time, load level, active modules |
| `/tyrian reload` | Reloads `tyrian.yml` |
| `/tyrian op list` | Approved operators |
| `tyrian op approve <player>` / `revoke <player>` | Changes the list, **console only** |
| `/tyrian testalert` | Sends a test alert to the console, staff and Discord |
| `/tyrian kb` | Shows knockback values |
| `/tyrian kb <name> <value>` | Changes and saves one value |
| `/tyrian kb reset` | Back to 1.8 values |

`tyrian.command` and `tyrian.alerts` (operators), `tyrian.combat.bypass` (nobody).

## Operator approval

With `security.op-guard.require-approval` on, nobody can be operator unless they are on the approved list. That includes `/op` by another operator, the console, plugins and edits of `ops.json`: anyone else is refused, or removed within 5 seconds, and an alert is sent. Existing operators are approved on the first start.

`/op` still prints its normal success message when it was refused. The alert right after it is what counts.

It does not cover permissions: a permission plugin can still give someone `*`.

## Scanner scoring

Each rule counts once per jar. Jars are reported from 5 points (`report-score`).

| Points | Rule |
|---|---|
| quarantine | Class or file that only exists in fractureiser, Skyrage, the javassist or the Thicc Industries backdoor |
| 8 | Contains an address used by known malware |
| 5 | Class hidden as another file type or as a folder; archive bomb |
| 4 | Starts system processes |
| 3 | Changes operator status; writes jar files; hidden archive; talks to pastebin or a Telegram bot |
| 2 | Fixed Discord webhook; creates classes at runtime; damaged archive or classes |
| 1 | Native code; opens a port; loads extra jars |

A report is a reason to look closer, not a verdict: big legitimate plugins can reach 5 points. A clean result does not prove that a jar is safe either.

## Good to know

- Remove OldCombatMechanics and similar plugins, or turn off the matching options here. Both would change the same hits.
- Swords carry a small item component while blocking is on. It is removed again when the sword is in a player's inventory in a world with modern combat, or after blocking is turned off.
- Protection enchantments, Resistance and golden apples keep their 1.21 behaviour.
- Do not report problems to Purpur or Paper unless they also happen on their unmodified jars.

## Where things are

Tyrian's code: `purpur-server/src/main/java/com/tyrianplugins/tyrian`. Changes to existing files are marked `// Tyrian` in the patches.

## License

Purpur's patches are MIT, see [LICENSE](LICENSE). Tyrian's additions are MIT as well. The compiled server contains Paper, Spigot and CraftBukkit code, so distributing the jar falls under the GPLv3.
