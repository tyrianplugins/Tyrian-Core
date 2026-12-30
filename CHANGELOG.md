# Changelog

Every change to the core gets a section here. The newest one becomes the text of the GitHub release, and the build fails if it is missing.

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
