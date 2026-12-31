# Changelog

Every change to the core gets a section here. The newest one becomes the text of the GitHub release, and the build fails if it is missing.

## 2.1.0 (2026-12-31)

**BuDly 2: a much stronger anticheat.**

### Added
- **A simulation engine**, built from [GrimAC](https://github.com/GrimAnticheat/Grim) and part of the server jar. It calculates every movement that is possible in the real game and compares it with what the player did: fly, speed, step, timer, no fall, no slow, no knockback, reach from 3.0005 blocks, hit boxes, scaffold, fast break, elytra and vehicle cheats, broken packets and crash exploits.
- **A neural network for aim.** It learned from the recorded aim of about 1,300 real players and from many kinds of aimbots, and runs on your own server without sending anything. It only alerts staff.
- `/budly <player>` also shows the AI score.

### Changed
- New servers start with `budly.action: stop`, which pulls cheaters back and cancels impossible hits. **Existing servers keep their setting**, use `/budly stop` to switch.
- The simple movement checks of 2.0.0 only run when the engine is off.
- The engine stays off if you have GrimAC as a plugin. Turn it off yourself with `budly.engine: false`.

## 2.0.0 (2026-12-31)

**World backups, the BuDly anticheat, a stronger antibot, and a server that starts faster and needs less memory.**

### Added
- **World backups:** every 6 hours while people play, the last 8 are kept. Unchanged files take no extra space, and nothing is copied while the game waits. `tyrian backup restore latest` in the console puts one back on the next start. The worlds from before are kept, not deleted.
- **BuDly, the anticheat:** auto clicker, fly, speed, high jump, no fall, timer, reach, aim, hitting several targets at once and hitting without moving the arm. `/budly <player>` shows clicks per second, their rhythm and what failed. It only alerts at first. Use `/budly stop` to pull cheaters back and cancel their hits, or `/budly kick`.
- **Start cache** in `start.sh` (Linux): the second start and later ones take about 7 instead of 12 seconds on Java 25, and 9 instead of 13 on Java 21.

### Improved
- **Memory:** the start scripts reserved everything at once. Now the process grows only when needed and gives memory back. With 4 players, 1200 mobs and a limit of 4 GB it needed 2.0 GB instead of 4.3 GB, at the same speed. `./start.sh 4 lean` needs 1.4 GB, but ticks take about 1 ms longer. **Download the start script again to get this.**
- **Antibot:** the push that checks new players now has a random strength and the answer must follow Minecraft's gravity, so replaying a recording does not work. During an attack it has to work twice.
- Addresses that keep failing are cut off for 10 minutes before they cost anything. During an attack only a few new players per network get in. IPv6 is counted per home, not per address.
- Five failed movement checks within a minute also start attack mode.
- New players cannot send links or server addresses for 10 minutes, and three new players cannot say the same thing within a minute.
- Plugin jars are scanned on all processor cores.

## 1.6.0 (2026-12-30)

**The security release.**

### Added
- **`/tyrian plugin info <plugin>`**: version, file, hash, scan result, contacted websites, console commands and everything it was caught doing. `/tyrian plugin list` sorts all plugins by suspicion.
- **Malware list:** jars and single classes are compared with known malicious files before any plugin runs. The shared list is [malware-hashes.txt](malware-hashes.txt), your own hashes go into `tyrian-malware-hashes.txt`. The shared list is empty at the start. Turn the download off with `security.malware-list.download`.
- **Staff log:** commands of operators, the console and RCON go to `logs/tyrian-staff.log` and to Discord, with a webhook of its own if you like. Login and password commands are never logged.
- **Dupe alert:** tells you when a player suddenly owns many diamonds, netherite, totems, shulker boxes and so on that did not come from a chest or the ground. It only alerts, it never takes anything.

### Improved firewall
- Rules for single plugins, from the console: `tyrian firewall allow | block <plugin> <host>`.
- `tyrian firewall lock` allows what every plugin has contacted so far and blocks everything new.
- Remembers contacted hosts over restarts, and how often.
- Also covers name lookups, code that a plugin downloads and runs later, and UDP of contained plugins.
- Reports connections to bare IP addresses and plugins that open a port.

### Improved scanner
- **Far fewer false alarms.** Tested with popular plugins, the old scoring warned about EssentialsX, CoreProtect, WorldGuard and six others. Things that good plugins do too now count 2 points together at most. This also lowers the risk that containment stops a good plugin.
- New: hidden web addresses, hidden calls, web addresses without a name, confusing class names, and chat commands that give operator or start programs.
- A weekly check starts the server with popular plugins to keep it that way.

## 1.5.2 (2026-12-30)

### Added
- **`/tyrian combat off`** switches everything back to normal Minecraft combat at once, so other combat plugins get a clean base: attack cooldown, sweep hits, sounds, damage, armor, regeneration, hit immunity, ender pearl cooldown and knockback. Swords lose the marker for blocking. `/tyrian combat on` brings the 1.8 combat back with your settings.

## 1.5.1 (2026-12-30)

### Added
- **`/tyrian kb off`** switches to normal Minecraft knockback, `/tyrian kb on` back to 1.8 knockback. It works from the next hit, is saved, and keeps your values. The rest of the 1.8 combat is not affected.
- `/tyrian kb` shows whether 1.8 knockback is on.

## 1.5.0 (2026-12-30)

**The performance release**, and the first one with measurements.

| Server | Tick time | Memory in use | Chunks a player's game draws |
|---|---|---|---|
| Purpur | 27.5 ms | 627 MB | 473 |
| **Tyrian, default settings** | **22.6 ms (-18%)** | 631 MB | 473 |
| Tyrian, idle mobs always slowed | 19.4 ms (-29%) | 620 MB | 473 |
| Tyrian + `/tyrian optimize` | 23.8 ms (-13%) | 598 MB (-5%) | 329 (-30%) |
| Tyrian + optimize, Java 25 | 23.3 ms (-15%) | **553 MB (-12%)** | 329 (-30%) |

Four players and 1200 mobs in the same world, one minute average on a GitHub test machine. Your numbers will differ, and differences of one millisecond mean nothing.

### Added
- **`/fps off | medium | max` for every player:** their own game draws fewer chunks, dropped items, TNT and decorations. The choice is remembered. Everyone also gets a generous limit, so 1000 items in one place no longer freeze weak computers.
- **`/tyrian optimize`** shows 18 faster values for Minecraft, Spigot and Paper settings. `apply` changes only those that are still the default and keeps a backup, `undo` brings the old files back.
- **`/tyrian memory`** shows what the server really needs, and which start options to improve.
- **Start scripts** with suitable Java options: `scripts/start.sh` and `scripts/start.bat`.
- The load governor also reacts when the memory is nearly full, by loading fewer chunks.
- A benchmark against Purpur that anyone can run under **Actions**.

### Improved
- Idle mobs: the version from 1.3.0 started at 32 blocks, where Paper already lets most mobs rest, so it had almost no effect. It now starts at 16 blocks and slows down in two steps, still only while the server is under load.
- The block log keeps repeated texts in memory only once.

### Check after updating
- `/tyrian optimize apply` lowers the simulation distance to 6. Farms further than 6 chunks from every player then stop. Look at the list before you apply it.

## 1.4.0 (2026-12-30)

**Antibot, and texts in English and Hungarian.**

### Added
- **Antibot.** New players join twice: the first join is sent back with a friendly message. Then a tiny push shows whether their client moves like a real one; until it does, they cannot chat, use commands, build or fight. Players who have been on the server before notice nothing.
- **Name patterns:** waves of names such as `Bot_1234` and `Bot_1235` are refused for 10 minutes.
- **Attack mode** starts by itself when many new players join at once, limits new joins, asks for a server list refresh and sends an alert when it starts and ends. `/tyrian antibot` shows the state, `on` and `off` switch it by hand.
- **Languages:** `language: "auto"`, `"en"` or `"hu"`. Auto shows Hungarian to players whose game is in Hungarian. Texts you changed yourself stay as they are.
- **Real players in the build:** bots now join, fight, block with a sword, open doors, dig and are rolled back before every release.

### Check after updating
- On a server that uses a proxy without IP forwarding, limits per IP address are skipped, because everybody has the proxy's address.
- If a login plugin uses other commands than `/login` and `/register`, add them to `antibot.movement-check.allowed-commands`.

## 1.3.0 (2026-12-30)

**The security release.** Plugins are now watched while they run, and a caught backdoor is removed and undone.

### Added
- **Plugin firewall:** logs which plugin connects to which host in `logs/tyrian-firewall.log` and `/tyrian firewall`. Known malware addresses are always blocked; `mode: "block"` allows only the hosts you list.
- **Hidden IP addresses:** plugins see a stand-in instead of players' real IPs, and cannot look up the server's own public IP. Plugins that need real addresses go on a list, which already contains common ban, login and anti-cheat plugins.
- **Containment:** when the evidence against a plugin is strong enough, it is disabled, its jar is quarantined and it never loads again. Operators, permissions, whitelist, bans and LuckPerms grants it made are undone, and other jars it infected are restored from a backup.
- **Process guard:** plugins cannot start programs on your machine.
- **Anti-grief:** block log with `/tyrian rollback <player> <minutes>`, alerts when somebody tears down other people's builds, optional limits for new players and optional explosion protection.
- `/tyrian lag` lists the most crowded chunks.

### Performance
- While the server is under load, idle mobs more than 32 blocks from every player tick half as often.

### Check after updating
- If a plugin needs real IP addresses and is not on the default list, add it to `security.ip-privacy.trusted-plugins`. The console names every plugin that gets stand-ins.
- Menu plugins that give players operator for a moment to run a command can be contained. Add them to `security.trusted-plugins`, or better, stop using that function.

## 1.2.0 (2026-12-30)

### Added
- **Operator approval:** only approved players can be operator, no matter who gives it to them. Approve in the console with `tyrian op approve <player>`. Every approval sends an alert.
- Edits of `ops.json` while the server is off are noticed and undone.

### Check after updating
- Everyone who is operator at the first start is approved. Look for the alert "Existing operators approved" and revoke anyone you do not know.

## 1.1.0 (2026-12-30)

### Added
- **Quality of life:** double doors, hotbar refill, durability warning, death location, tree feller and fast leaf decay.
- `/tyrian testalert` to check the Discord webhook.

### Improved
- The op guard now protects the operator list itself, so `execute run op` and calls to internal code are caught too.

## 1.0.0 (2026-12-30)

First release, based on Purpur 1.21.11.

### Added
- **1.8 combat:** no attack cooldown, sword blocking, 1.8 knockback, damage, armor and regeneration, all configurable.
- **Load governor** and cheaper line-of-sight checks for idle mobs.
- **Security:** plugin jar scanner, op guard and Discord alerts.
- **Gameplay:** combat tag, soup healing, right-click harvest and player head drops.
