<div align="center">
<img src=".github/assets/logo.png" alt="Tyrian logo" width="180">

# Tyrian Core

[![Build](https://github.com/tyrianplugins/Tyrian-Core/actions/workflows/build.yml/badge.svg)](https://github.com/tyrianplugins/Tyrian-Core/actions/workflows/build.yml)

**[Download the latest release](https://github.com/tyrianplugins/Tyrian-Core/releases/latest)** · **[Changelog](CHANGELOG.md)**

</div>

A Minecraft 1.21.11 server core based on [Purpur](https://github.com/PurpurMC/Purpur) (commit `f57bd86`), with configurable 1.8-style PvP, load control and protection against malicious plugins. Paper, Spigot and Purpur plugins keep working, and `purpur.yml` and the Paper configs stay where they are. Everything new is in `tyrian.yml`.

## Install

You need Java 21. Put the jar from the latest release into your server folder and run:

```
java -Xms4G -Xmx4G -jar tyrian-1.21.11-BUILD.jar --nogui
```

Better: use [start.sh](scripts/start.sh) or [start.bat](scripts/start.bat). They need about half of the memory (2.0 instead of 4.3 GB in the test below), and `start.sh` also starts faster from the second time on.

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
| | Idle mobs from 16 blocks on tick less often under load | on |
| | `/fps`: every player can make his own game draw less | on |
| | `/tyrian optimize`: faster settings for Spigot and Paper, with undo | by command |
| | Load governor: lowers simulation distance and mob caps above 42 ms per tick or when the memory is nearly full, restores them later | on |
| Security | Plugin firewall: logs every host a plugin contacts, blocks known malware | log |
| | Players' IP addresses are hidden from plugins that do not need them | on |
| | Plugins cannot look up the server's own IP or start programs | on |
| | Containment: a caught backdoor is disabled, quarantined and undone | on |
| | Plugin jars are scanned before any of their code runs | on |
| | Known malware is moved to `plugins/.tyrian-quarantine` | on |
| | Jars and classes on the [malware list](malware-hashes.txt) never run | on |
| | Staff log: commands of operators and the console, in a file and on Discord | on |
| | Dupe alert for diamonds, netherite, totems, shulker boxes and more | on |
| | Warning when a jar changed but its version did not | on |
| | Op guard: reports (or blocks) plugins that give operator, whichever way they do it | alert |
| | Operator approval: only approved players can be operator, every approval sends an alert | on |
| | Discord webhook alerts | not set |
| BuDly | Anticheat: simulation engine from GrimAC, neural network for aim, auto clicker checks | stop |
| Backups | All worlds every 6 hours, restore with one command | on |
| Antibot | New players join twice and must move like a real client; similar names and join floods are refused | on |
| Languages | English and Hungarian texts, chosen by the player's game | auto |
| Anti-grief | Block log with rollback, alerts for mass destruction | on |
| | Limits for new players, explosion protection | off |
| Quality of life | Double doors open together, hotbar refill, durability warning, death location | on |
| | Tree feller, fast leaf decay | off |
| Gameplay | Combat tag, soup healing, right-click harvest, player head drops | off |

Combat can be limited to some worlds with `combat.legacy-worlds` and `combat.modern-worlds`.

## Commands and permissions

| Command | Effect |
|---|---|
| `/tyrian status` | Tick time, load level, active modules |
| `/tyrian reload` | Reloads `tyrian.yml` |
| `/tyrian firewall [plugin]` | Which plugin contacted which host |
| `tyrian firewall <allow \| block> <plugin> <host>` | A rule for one plugin, `*` for all hosts, **console only** |
| `tyrian firewall lock` | Allows only what plugins have contacted so far, **console only** |
| `/budly [player]` | Suspicious players, or everything about one player |
| `/budly <alert \| stop \| kick \| off>` | What BuDly does with cheaters |
| `/tyrian backup <now \| list>` | Makes or lists backups |
| `tyrian backup restore <name \| latest>` | Stops the server and puts the backup back on the next start, **console only** |
| `/tyrian plugin list` | All plugins, the most suspicious first |
| `/tyrian plugin info <plugin>` | Everything known about a plugin |
| `/tyrian antibot [on \| off]` | State of the antibot, or switch attack mode by hand |
| `/fps <off \| medium \| max>` | For every player: more FPS |
| `/tyrian optimize [apply \| undo]` | Faster server settings |
| `/tyrian memory` | Memory use and advice |
| `/tyrian lag` | The most crowded chunks |
| `/tyrian rollback <player> <minutes> [preview]` | Undoes a player's block changes |
| `tyrian plugin restore <plugin>` | Puts a contained plugin back, **console only** |
| `/tyrian op list` | Approved operators |
| `tyrian op approve <player>` / `revoke <player>` | Changes the list, **console only** |
| `/tyrian testalert` | Sends a test alert to the console, staff and Discord |
| `/tyrian combat <on \| off>` | All of the 1.8 combat, or completely normal Minecraft combat |
| `/tyrian kb <on \| off>` | 1.8 knockback on, or normal Minecraft knockback |
| `/tyrian kb` | Shows knockback values |
| `/tyrian kb <name> <value>` | Changes and saves one value |
| `/tyrian kb reset` | Back to 1.8 values |

`tyrian.command`, `tyrian.alerts`, `tyrian.rollback` and `tyrian.grief.bypass` (operators), `tyrian.budly` (operators), `tyrian.combat.bypass`, `tyrian.dupe.bypass` and `tyrian.budly.bypass` (nobody). Commands of players with `tyrian.staff` (operators) are logged.

## Performance

| Server | Tick time | Memory in use | Chunks a player's game draws |
|---|---|---|---|
| Purpur | 27.5 ms | 627 MB | 473 |
| **Tyrian, default settings** | **22.6 ms (-18%)** | 631 MB | 473 |
| Tyrian, idle mobs always slowed | 19.4 ms (-29%) | 620 MB | 473 |
| Tyrian + `/tyrian optimize` | 23.8 ms (-13%) | 598 MB (-5%) | 329 (-30%) |
| Tyrian + optimize, Java 25 | 23.3 ms (-15%) | **553 MB (-12%)** | 329 (-30%) |

Measured with [this benchmark](scripts/benchmark/bench.mjs): four players, 1200 mobs, the same world, one minute average on a shared GitHub machine. Differences of about one millisecond are noise.

**Where the time goes** (Java Flight Recorder, same test, share of the main thread):

| Share | What |
|---|---|
| 78% | Mobs and other entities, of which: |
| 38% | - zombies |
| 13% | - villagers |
| 13% | - path finding of all mobs |
| 12% | Chunks: random ticks, spawning, sending |

So fewer mobs help more than any other setting. `/tyrian lag` shows where they are.

- **More speed:** set `performance.idle-mobs.only-under-load: false`. Idle mobs further than 16 blocks away then always move more slowly, which players can see.
- **Less memory:** `./start.sh 4 lean` needs 1.4 GB in the same test, but ticks take about 1 ms longer. Apart from that, fewer chunks help most, so lower `view-distance`. Java 25 with the start script saves a little more.
- **More FPS for players:** the server decides how much their game has to draw. `/fps max` limits it to 4 chunks and the nearest 25 items.

## Containment

A plugin is contained at 10 points (`security.containment.score`). Its jar scan score counts, plus once for each thing it does:

| Points | What the plugin did |
|---|---|
| 10 | Contacted a known malware address, or tried to approve an operator |
| 7 | Tried to make an unapproved player operator, or gave `*` through the console |
| 5 | Tried to start a program |
| 2 | Tried to look up the server's own IP address, or connected to a bare IP address |

It is then cut off from the network and the console at once. In the next tick it is disabled, its jar goes to `plugins/.tyrian-quarantine`, and its operators, permissions, whitelist and ban changes and LuckPerms grants are undone. Plugin jars it changed are restored from `plugins/.tyrian-backup`.

**What cannot be undone:** items, money, world changes, files other than plugin jars, and anything that was already sent out. If a backdoor was caught, change your passwords and check the machine.

**Limits:** the checks are built into plugin code as it loads. A plugin runs inside the same Java process as the server, so malware written specifically against Tyrian can get around them. Player IPs can still be read through Minecraft's internal code.

## Antibot

| Step | Who | What happens |
|---|---|---|
| 1 | Played before, whitelisted or operator | Joins directly, only the limit per IP address applies |
| 2 | New player, first join | Sent back with "Please join the server again!" |
| 3 | New player, second join | Gets in, a tiny push of random strength checks the movement within about two seconds |
| 4 | Passed | Never checked again |

During an attack, step 3 also needs a refresh of the server list and a second push, only a few new players get in every 10 seconds, and at most three a minute from one network. Addresses that keep failing are cut off for 10 minutes.

**Limits:** bots that simulate Minecraft's movement and come back slowly can pass. Behind Velocity or BungeeCord the proxy needs its own antibot, because bots reach it first. Nothing in a Minecraft server stops a DDoS that fills the network connection.

## Firewall

By default it only logs, and blocks known malware. For a strict server, let it run for a few days, check `/tyrian firewall`, then type `tyrian firewall lock` into the console. New or updated plugins that need another host then have to be allowed by hand.

## Dupe alert

It compares what players own every five seconds. Blocks count as nine items, and shulker boxes and bundles are opened. Taking things from a chest or the ground is fine. Kits, shops and `/give` look the same as a dupe, so raise the limits under `security.dupe-alert.limits` or give `tyrian.dupe.bypass` if you use them a lot. Mining and trading rarely reach the limits. Items duplicated inside a chest or on the ground are not noticed.

## Malware list

The shared list is downloaded from this repository at every start, and nothing is sent. Whoever controls this repository can therefore stop a plugin on your server. If you do not want that, set `security.malware-list.download: false` and only use your own file. A match goes to `plugins/.tyrian-quarantine` and can be put back.

## BuDly

BuDly is made of three parts that report to one place:

| Part | Finds |
|---|---|
| **Engine**, built from [GrimAC](https://github.com/GrimAnticheat/Grim) | Fly, speed, step, timer, no fall, no slow, no knockback, reach, hit boxes, scaffold, fast break, elytra and vehicle cheats, broken packets |
| **Neural network** | Aimbots and aim assist, also smooth ones |
| **Own checks** | Auto clickers, hits outside of the view, several targets at once, hits without moving the arm |

`/budly stop` pulls cheaters back and cancels impossible hits, `/budly alert` only tells staff, `/budly kick` also kicks. Everything is in `logs/tyrian-budly.log`. The engine has its own settings in `plugins/BuDly` and its own command `/grim`.

**The neural network** was trained with [the Aim Dataset for Minecraft](https://www.kaggle.com/datasets/finalboolean/aim-dataset-for-minecraft) (MIT licence), the aim of real players on a PvP server. It was then tested on 382 honest players that it had never seen, with 33 hours of fighting: one was suspected wrongly, and more than 99% of the simulated aimbots were found. The limit on the server is stricter than in that test. Real cheat clients can behave differently, so it only alerts staff: watch the player before you punish. How it was made is in [train.py](scripts/budly-ai/train.py).

**Limits:** tested with bots that behave honestly and bots that cheat, not with real cheat clients. Auto clickers that vary their speed like a person are not found. Bedrock players are mostly skipped.

**Licence:** GrimAC is under the [GPLv3](https://github.com/GrimAnticheat/Grim/blob/2.0/LICENSE), and so is the engine. [build.sh](scripts/budly-engine/build.sh) builds it from the original source and holds every change to it.

## Backups

They are plain folders in `tyrian-backups`, one per backup, and each looks complete. Do not edit files in there: backups share files that did not change. While a backup is saved the game pauses as long as for `/save-all`, the log says how long.

- Only worlds and player data are included, no plugin folders.
- They are on the same disk as the server. Copy them to another place now and then, a broken disk takes both.
- If your host does not start the server again by itself after a restore, start it by hand.

## Anti-grief

`/tyrian rollback Steve 30` undoes what Steve changed in the last 30 minutes, newest first. Blocks that somebody else changed afterwards are skipped. Contents of chests are not restored, and neither are liquids that flowed or fire that spread. Add `preview` to only count.

## Operator approval

With `security.op-guard.require-approval` on, nobody can be operator unless they are on the approved list. That includes `/op` by another operator, the console, plugins and edits of `ops.json`: anyone else is refused, or removed within 5 seconds, and an alert is sent. Existing operators are approved on the first start.

`/op` still prints its normal success message when it was refused. The alert right after it is what counts.

It does not cover permissions: a permission plugin can still give someone `*`.

## Scanner scoring

Each rule counts once per jar. Jars are reported from 5 points (`report-score`).

| Points | Rule |
|---|---|
| quarantine | On the malware list, or a class or file that only exists in fractureiser, Skyrage, the javassist or the Thicc Industries backdoor |
| 8 | Contains an address used by known malware |
| 5 | Class hidden as another file type or as a folder; archive bomb; a class that reads chat or commands and gives operator or starts programs |
| 4 | Hidden (encoded) web address; hidden call to give operator or start programs |
| 3 | Web address without a name; talks to pastebin or a Telegram bot |
| 2 | Gives operator; fixed Discord webhook; hidden archive; confusing class names; damaged archive or classes |
| 1 | Starts programs, writes jars, creates classes, loads native code or extra jars, opens a port. All of these together count 2 at most |

A report is a reason to look closer, not a verdict. A clean result does not prove that a jar is safe either.

## Good to know

- Using another combat or knockback plugin, such as OldCombatMechanics? Run `/tyrian combat off`, or turn off the matching options here. Otherwise both change the same hits.
- Swords carry a small item component while blocking is on. It is removed again when the sword is in a player's inventory in a world with modern combat, or after blocking is turned off.
- Protection enchantments, Resistance and golden apples keep their 1.21 behaviour.
- Do not report problems to Purpur or Paper unless they also happen on their unmodified jars.

## Changing the core

Add a section at the top of [CHANGELOG.md](CHANGELOG.md) for every change. The build checks this, and the section becomes the release text. Changes to texts or images alone do not create a release.

## Where things are

Tyrian's code: `purpur-server/src/main/java/com/tyrianplugins/tyrian`. Changes to existing files are marked `// Tyrian` in the patches.

## License

Purpur's patches are MIT, see [LICENSE](LICENSE). Tyrian's additions are MIT as well. The compiled server contains Paper, Spigot and CraftBukkit code, so distributing the jar falls under the GPLv3.
