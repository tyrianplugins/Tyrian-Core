package com.tyrianplugins.tyrian.command;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import com.tyrianplugins.tyrian.Tyrian;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import com.tyrianplugins.tyrian.combat.CombatListener;
import com.tyrianplugins.tyrian.combat.LegacyCombat;
import com.tyrianplugins.tyrian.grief.BlockLog;
import com.tyrianplugins.tyrian.perf.LagReport;
import com.tyrianplugins.tyrian.perf.LoadGovernor;
import com.tyrianplugins.tyrian.perf.Memory;
import com.tyrianplugins.tyrian.perf.Optimizer;
import com.tyrianplugins.tyrian.backup.Backups;
import com.tyrianplugins.tyrian.security.Alerts;
import com.tyrianplugins.tyrian.security.ApprovedOperators;
import com.tyrianplugins.tyrian.security.Containment;
import com.tyrianplugins.tyrian.security.Firewall;
import com.tyrianplugins.tyrian.security.OpGuard;
import com.tyrianplugins.tyrian.security.PluginReport;
import com.tyrianplugins.tyrian.security.PluginScanner;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.jetbrains.annotations.NotNull;

/** /tyrian status | reload | kb | op | testalert */
public final class TyrianCommand extends Command {

    private static final TextColor PURPLE = TextColor.color(0xB0305E);
    private static final String KB = "combat.legacy.knockback.";
    private static final Map<String, Double> KNOCKBACK = new LinkedHashMap<>();

    static {
        KNOCKBACK.put("friction", 0.5);
        KNOCKBACK.put("horizontal", 0.4);
        KNOCKBACK.put("vertical", 0.4);
        KNOCKBACK.put("vertical-limit", 0.4);
        KNOCKBACK.put("extra-horizontal", 0.5);
        KNOCKBACK.put("extra-vertical", 0.1);
    }

    public TyrianCommand() {
        super("tyrian", "Tyrian settings and status", "/tyrian <status | reload | combat | kb | op | plugin | backup | firewall | lag | rollback | antibot | memory | optimize | testalert>", List.of());
        for (final String name : List.of("tyrian.command", "tyrian.alerts", "tyrian.rollback", "tyrian.staff", "tyrian.grief.bypass", "tyrian.combat.bypass", "tyrian.dupe.bypass")) {
            if (Bukkit.getPluginManager().getPermission(name) == null) {
                Bukkit.getPluginManager().addPermission(new Permission(name, name.equals("tyrian.combat.bypass") || name.equals("tyrian.dupe.bypass") ? PermissionDefault.FALSE : PermissionDefault.OP));
            }
        }
        this.setPermission("tyrian.command");
    }

    @Override
    public boolean execute(final @NotNull CommandSender sender, final @NotNull String label, final @NotNull String @NotNull [] args) {
        if (!this.testPermission(sender)) {
            return true;
        }
        switch (args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> this.status(sender);
            case "reload" -> sender.sendMessage(Tyrian.reload()
                ? Component.text("tyrian.yml reloaded", NamedTextColor.GREEN)
                : Component.text("tyrian.yml has a syntax error, see the console. The old settings are still active.", NamedTextColor.RED));
            case "testalert" -> {
                Alerts.send("Test alert", "Sent by " + sender.getName() + ". Alerts work.");
                sender.sendMessage(Alerts.hasWebhook()
                    ? Component.text("Sent to Discord. If nothing arrives, check the console.", NamedTextColor.GREEN)
                    : Component.text("No valid Discord webhook is set, so this only went to the console and online staff.", NamedTextColor.YELLOW));
            }
            case "plugin" -> this.plugin(sender, args);
            case "backup" -> this.backup(sender, args);
            case "firewall" -> this.firewall(sender, args);
            case "antibot" -> {
                if (args.length == 2 && (args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
                    Tyrian.joinGate().force(args[1].equalsIgnoreCase("on"));
                }
                line(sender, "Antibot", Tyrian.joinGate().describe());
            }
            case "memory" -> Memory.report().forEach(text -> sender.sendMessage(Component.text(text, NamedTextColor.GRAY)));
            case "optimize" -> this.optimize(sender, args);
            case "lag" -> LagReport.send(sender);
            case "rollback" -> this.rollback(sender, args);
            case "op" -> this.operators(sender, args);
            case "combat" -> this.combat(sender, args);
            case "kb" -> this.knockback(sender, args);
            default -> sender.sendMessage(Component.text("Usage: " + this.usageMessage, NamedTextColor.RED));
        }
        return true;
    }

    private void status(final CommandSender sender) {
        final LoadGovernor governor = Tyrian.governor();
        line(sender, "Tick time", String.format(Locale.ROOT, "%.1f ms (%.1f TPS)", Bukkit.getAverageTickTime(), Math.min(20, Bukkit.getTPS()[0])));
        line(sender, "Load level", !TyrianConfig.bool("performance.load-governor.enabled") ? "off" : governor == null ? "0" : String.valueOf(governor.level()));
        line(sender, "1.8 combat", !LegacyCombat.enabled() ? "off"
            : sender instanceof final Player player ? (LegacyCombat.active(player) ? "on in this world" : "off in this world") : "on");
        line(sender, "Op guard", OpGuard.mode());
        line(sender, "Op approval", ApprovedOperators.active() ? "on, " + ApprovedOperators.list().size() + " approved" : "off");
        line(sender, "Antibot", Tyrian.joinGate().describe());
        line(sender, "Plugin scanner", TyrianConfig.bool("security.plugin-scanner.enabled") ? "on" : "off");
    }

    private void backup(final CommandSender sender, final String[] args) {
        final String action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        try {
            switch (action) {
                case "now" -> {
                    sender.sendMessage(Component.text(Tyrian.backups().create(text -> sender.sendMessage(Component.text(text, NamedTextColor.GREEN)))
                        ? "Backup started" : "A backup is already running", NamedTextColor.GRAY));
                }
                case "list" -> {
                    final List<String> names = Backups.names();
                    sender.sendMessage(Component.text(names.isEmpty() ? "There are no backups yet" : "Backups, oldest first: " + String.join(", ", names), NamedTextColor.GRAY));
                }
                case "restore" -> {
                    if (args.length < 3) {
                        sender.sendMessage(Component.text("Usage: tyrian backup restore <name | latest>", NamedTextColor.RED));
                        return;
                    }
                    if (this.notConsole(sender, "restore a world backup")) {
                        return;
                    }
                    final List<String> names = Backups.names();
                    final String name = args[2].equalsIgnoreCase("latest") && !names.isEmpty() ? names.getLast() : args[2];
                    if (!names.contains(name)) {
                        sender.sendMessage(Component.text("There is no backup " + name + ". See: tyrian backup list", NamedTextColor.RED));
                        return;
                    }
                    if (Backups.isRunning()) {
                        sender.sendMessage(Component.text("Wait until the running backup is done", NamedTextColor.RED));
                        return;
                    }
                    Backups.requestRestore(name);
                    sender.sendMessage(Component.text("The server stops now. Backup " + name + " is put back on the next start, the current worlds are kept in the backup folder", NamedTextColor.GREEN));
                    Bukkit.getScheduler().runTaskLater(com.tyrianplugins.tyrian.TyrianPlugin.INSTANCE, Bukkit::shutdown, 40L);
                }
                default -> sender.sendMessage(Component.text("Usage: /tyrian backup <now | list | restore <name | latest>>", NamedTextColor.RED));
            }
        } catch (final java.io.IOException ex) {
            sender.sendMessage(Component.text("That did not work: " + ex.getMessage(), NamedTextColor.RED));
        }
    }

    private void plugin(final CommandSender sender, final String[] args) {
        if (args.length == 2 && args[1].equalsIgnoreCase("list")) {
            for (final PluginReport.Summary summary : PluginReport.all()) {
                sender.sendMessage(Component.text(summary.points() + "  ", summary.points() >= 5 ? NamedTextColor.RED : summary.points() > 0 ? NamedTextColor.YELLOW : NamedTextColor.GREEN)
                    .append(Component.text(summary.plugin() + (summary.contained() ? " (contained)" : ""), NamedTextColor.WHITE).clickEvent(ClickEvent.suggestCommand("/tyrian plugin info " + summary.plugin()))));
            }
            return;
        }
        if (args.length == 3 && args[1].equalsIgnoreCase("info")) {
            final List<String> report = PluginReport.of(args[2]);
            if (report == null) {
                sender.sendMessage(Component.text("There is no plugin named " + args[2], NamedTextColor.RED));
                return;
            }
            sender.sendMessage(Component.text(args[2], PURPLE));
            report.forEach(text -> sender.sendMessage(Component.text(text, NamedTextColor.GRAY)));
            return;
        }
        if (args.length != 3 || !args[1].equalsIgnoreCase("restore")) {
            sender.sendMessage(Component.text("Usage: /tyrian plugin <list | info <plugin> | restore <plugin>>", NamedTextColor.RED));
            return;
        }
        if (this.notConsole(sender, "restore " + args[2])) {
            return;
        }
        try {
            sender.sendMessage(PluginScanner.restore(args[2])
                ? Component.text(args[2] + " is back and loads on the next start. Add it to security.trusted-plugins first, or it can be contained again.", NamedTextColor.GREEN)
                : Component.text("There is no plugin named " + args[2] + " in plugins/.tyrian-quarantine", NamedTextColor.YELLOW));
        } catch (final java.io.IOException ex) {
            sender.sendMessage(Component.text("Could not restore it: " + ex.getMessage(), NamedTextColor.RED));
        }
    }

    private void optimize(final CommandSender sender, final String[] args) {
        try {
            if (args.length == 2 && args[1].equalsIgnoreCase("undo")) {
                sender.sendMessage(Optimizer.undo() == null ? Component.text("There is no backup", NamedTextColor.YELLOW)
                    : Component.text("The old settings are back. Restart the server to use them.", NamedTextColor.GREEN));
                return;
            }
            final List<Optimizer.Change> changes = Optimizer.pending();
            if (changes.isEmpty()) {
                sender.sendMessage(Component.text("Nothing to do: every setting is already changed", NamedTextColor.GREEN));
                return;
            }
            for (final Optimizer.Change change : changes) {
                final String name = change.key().substring(change.key().startsWith("world-settings.default.") ? "world-settings.default.".length() : 0);
                sender.sendMessage(Component.text(name + ": " + change.from() + " -> " + change.to(), NamedTextColor.WHITE).append(Component.text("  " + change.effect(), NamedTextColor.GRAY)));
            }
            if (args.length == 2 && args[1].equalsIgnoreCase("apply")) {
                final java.nio.file.Path backup = Optimizer.apply(changes);
                sender.sendMessage(Component.text(changes.size() + " settings changed, old files are in " + backup + ". Restart the server to use them. Undo: /tyrian optimize undo", NamedTextColor.GREEN));
            } else {
                sender.sendMessage(Component.text(changes.size() + " settings can be faster. Your own changes are never touched. Apply: /tyrian optimize apply", NamedTextColor.YELLOW));
            }
        } catch (final java.io.IOException ex) {
            sender.sendMessage(Component.text("That did not work: " + ex.getMessage(), NamedTextColor.RED));
        }
    }

    /** For everything that weakens the protection: a stolen operator account or a plugin must not be able to do it. */
    private boolean notConsole(final CommandSender sender, final String action) {
        final String plugin = OpGuard.callingPlugin();
        if (sender instanceof ConsoleCommandSender && plugin == null) {
            return false;
        }
        Alerts.send("Attempt refused", (plugin != null ? "Plugin " + plugin : sender.getName()) + " tried to " + action);
        sender.sendMessage(Component.text("Only the server console can do this", NamedTextColor.RED));
        return true;
    }

    private void firewall(final CommandSender sender, final String[] args) {
        if (args.length == 4 && (args[1].equalsIgnoreCase("allow") || args[1].equalsIgnoreCase("block"))) {
            final boolean allow = args[1].equalsIgnoreCase("allow");
            if (!this.notConsole(sender, "change the firewall: " + String.join(" ", args))) {
                Firewall.addRule(args[2], allow, args[3]);
                sender.sendMessage(Component.text(args[2] + (allow ? " may" : " may not") + " connect to " + args[3], NamedTextColor.GREEN));
            }
            return;
        }
        if (args.length == 2 && args[1].equalsIgnoreCase("lock")) {
            if (!this.notConsole(sender, "lock the firewall")) {
                sender.sendMessage(Component.text("Locked. " + Firewall.lock() + " rules were added for what plugins have contacted so far, everything new is blocked. Undo: set security.firewall.mode to log", NamedTextColor.GREEN));
            }
            return;
        }
        final Map<String, Map<String, Firewall.Contact>> all = Firewall.connections();
        boolean shown = false;
        for (final Map.Entry<String, Map<String, Firewall.Contact>> entry : all.entrySet()) {
            if (args.length > 1 && !entry.getKey().equalsIgnoreCase(args[1])) {
                continue;
            }
            shown = true;
            Component hosts = Component.empty();
            for (final Map.Entry<String, Firewall.Contact> host : entry.getValue().entrySet()) {
                hosts = hosts.append(Component.text(host.getKey() + (host.getValue().blocked() ? " (blocked) " : " "), host.getValue().blocked() ? NamedTextColor.RED : NamedTextColor.WHITE));
            }
            sender.sendMessage(Component.text(entry.getKey() + ": ", PURPLE).append(hosts));
        }
        if (!shown) {
            sender.sendMessage(Component.text("No connections so far", NamedTextColor.GRAY));
        }
    }

    private void rollback(final CommandSender sender, final String[] args) {
        if (!sender.hasPermission("tyrian.rollback")) {
            sender.sendMessage(Component.text("You are missing the permission tyrian.rollback", NamedTextColor.RED));
            return;
        }
        final int minutes;
        try {
            minutes = args.length == 3 || args.length == 4 && args[3].equalsIgnoreCase("preview") ? Integer.parseInt(args[2]) : 0;
        } catch (final NumberFormatException ex) {
            sender.sendMessage(Component.text(args[2] + " is not a number", NamedTextColor.RED));
            return;
        }
        if (minutes <= 0) {
            sender.sendMessage(Component.text("Usage: /tyrian rollback <player> <minutes> [preview]", NamedTextColor.RED));
            return;
        }
        final List<BlockLog.Change> found = Tyrian.blockLog().find(args[1], System.currentTimeMillis() - minutes * 60_000L);
        if (found.isEmpty() || args.length == 4) {
            sender.sendMessage(Component.text(args[1] + " changed " + found.size() + " blocks in the last " + minutes + " minutes", NamedTextColor.YELLOW));
            return;
        }
        Command.broadcastCommandMessage(sender, "Rolling back " + found.size() + " changes by " + args[1]);
        Tyrian.blockLog().rollback(found, (restored, skipped) -> sender.sendMessage(Component.text("Restored " + restored + " blocks, skipped " + skipped
            + " that were changed again. Chest contents are not restored.", NamedTextColor.GREEN)));
    }

    private void operators(final CommandSender sender, final String[] args) {
        final String action = args.length < 2 ? "list" : args[1].toLowerCase(Locale.ROOT);
        if (action.equals("list")) {
            if (!ApprovedOperators.active()) {
                sender.sendMessage(Component.text("Operator approval is off (security.op-guard.require-approval)", NamedTextColor.YELLOW));
                return;
            }
            sender.sendMessage(Component.text("Approved operators: " + ApprovedOperators.list().size(), PURPLE));
            ApprovedOperators.list().forEach((id, name) -> line(sender, name, id + (Bukkit.getOfflinePlayer(id).isOp() ? " (operator)" : " (not operator)")));
            return;
        }
        if (args.length != 3 || !action.equals("approve") && !action.equals("revoke")) {
            sender.sendMessage(Component.text("Usage: /tyrian op <list | approve <player> | revoke <player>>", NamedTextColor.RED));
            return;
        }
        // A stolen operator account or a plugin must not be able to approve anyone.
        final String plugin = OpGuard.callingPlugin();
        if (!(sender instanceof ConsoleCommandSender) || plugin != null) {
            if (plugin != null) {
                Containment.reportSelfApproval(plugin);
            }
            Alerts.send("Approval attempt refused", (plugin != null ? "Plugin " + plugin : sender.getName()) + " tried to " + action + " " + args[2]);
            sender.sendMessage(Component.text("Only the server console can do this", NamedTextColor.RED));
            return;
        }
        if (!ApprovedOperators.active()) {
            sender.sendMessage(Component.text("Operator approval is off, or tyrian.yml has a syntax error", NamedTextColor.RED));
            return;
        }
        // Unknown names are looked up at Mojang, which must not block the server.
        Bukkit.getScheduler().runTaskAsynchronously(TyrianPlugin.INSTANCE, () -> {
            OfflinePlayer found;
            try {
                found = Bukkit.getOfflinePlayer(UUID.fromString(args[2]));
            } catch (final IllegalArgumentException notUuid) {
                found = Bukkit.getOfflinePlayer(args[2]);
            }
            final OfflinePlayer player = found;
            Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> this.changeApproval(sender, action.equals("approve"), player, args[2]));
        });
    }

    private void changeApproval(final CommandSender sender, final boolean approve, final OfflinePlayer player, final String input) {
        final UUID id = player.getUniqueId();
        final String name = player.getName() == null ? "unknown" : player.getName();
        if (approve && Bukkit.getOnlineMode() && id.version() == 3) { // made up locally because Mojang does not know the name
            sender.sendMessage(Component.text("There is no Minecraft account named " + input, NamedTextColor.RED));
            return;
        }
        final boolean changed = approve ? ApprovedOperators.approve(id, name) : ApprovedOperators.revoke(id);
        final String done = approve ? "Approved " + name + " (" + id + "). Give operator with: op " + name : "Revoked " + name + " (" + id + ")";
        final String nothing = name + " (" + id + ") is " + (approve ? "already" : "not") + " approved";
        sender.sendMessage(Component.text(changed ? done : nothing, changed ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
    }

    private void combat(final CommandSender sender, final String[] args) {
        if (args.length == 2 && (args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
            final boolean on = args[1].equalsIgnoreCase("on");
            TyrianConfig.set("combat.legacy.enabled", on);
            TyrianConfig.save();
            LegacyCombat.reload();
            Bukkit.getOnlinePlayers().forEach(CombatListener::refresh);
            sender.sendMessage(Component.text(on ? "1.8 combat is on"
                : "1.8 combat is off. Everything is normal Minecraft combat again, so other combat plugins can take over. Your settings are kept", NamedTextColor.GREEN));
            return;
        }
        line(sender, "1.8 combat", LegacyCombat.enabled() ? "on" : "off, normal Minecraft combat");
        sender.sendMessage(Component.text("Change it with /tyrian combat <on | off>", NamedTextColor.GRAY));
    }

    private void knockback(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            line(sender, "1.8 knockback", !LegacyCombat.enabled() ? "off, because 1.8 combat is off (/tyrian combat on)"
                : LegacyCombat.settings().knockback() ? "on" : "off, using normal Minecraft knockback");
            KNOCKBACK.forEach((key, vanilla) -> line(sender, key, TyrianConfig.decimal(KB + key, 0, 4) + " (1.8: " + vanilla + ")"));
            return;
        }
        final String key = args[1].toLowerCase(Locale.ROOT);
        if (args.length == 2 && (key.equals("on") || key.equals("off"))) {
            TyrianConfig.set(KB + "enabled", key.equals("on"));
            TyrianConfig.save();
            LegacyCombat.reload();
            sender.sendMessage(Component.text(key.equals("on") ? "1.8 knockback is on" : "1.8 knockback is off. Players now get normal Minecraft knockback, your values are kept. To turn off all of the 1.8 combat: /tyrian combat off", NamedTextColor.GREEN));
            return;
        }
        if (args.length == 2 && key.equals("reset")) {
            KNOCKBACK.forEach((name, vanilla) -> TyrianConfig.set(KB + name, vanilla));
        } else if (args.length == 3 && KNOCKBACK.containsKey(key)) {
            final double value;
            try {
                value = Double.parseDouble(args[2]);
            } catch (final NumberFormatException ex) {
                sender.sendMessage(Component.text(args[2] + " is not a number", NamedTextColor.RED));
                return;
            }
            final double max = key.equals("friction") ? 1 : 4;
            if (!(value >= 0 && value <= max)) {
                sender.sendMessage(Component.text(key + " must be between 0 and " + (int) max, NamedTextColor.RED));
                return;
            }
            TyrianConfig.set(KB + key, value);
        } else {
            sender.sendMessage(Component.text("Usage: /tyrian kb [on | off | reset | <" + String.join(" | ", KNOCKBACK.keySet()) + "> <value>]", NamedTextColor.RED));
            return;
        }
        TyrianConfig.save();
        LegacyCombat.reload();
        sender.sendMessage(Component.text("Knockback updated, active from the next hit" + (LegacyCombat.settings().knockback() ? "" : ". 1.8 knockback is off, turn it on with /tyrian kb on"), NamedTextColor.GREEN));
    }

    private static void line(final CommandSender sender, final String name, final String value) {
        sender.sendMessage(Component.text(name + ": ", PURPLE).append(Component.text(value, NamedTextColor.WHITE)));
    }

    @Override
    public @NotNull List<String> tabComplete(final @NotNull CommandSender sender, final @NotNull String alias, final @NotNull String @NotNull [] args) {
        if (!this.testPermissionSilent(sender)) {
            return List.of();
        }
        final Stream<String> options = switch (args.length) {
            case 1 -> Stream.of("status", "reload", "combat", "kb", "op", "plugin", "firewall", "lag", "rollback", "antibot", "memory", "optimize", "testalert");
            case 2 -> args[0].equalsIgnoreCase("kb") ? Stream.concat(KNOCKBACK.keySet().stream(), Stream.of("on", "off", "reset"))
                : args[0].equalsIgnoreCase("plugin") ? Stream.of("list", "info", "restore") : args[0].equalsIgnoreCase("backup") ? Stream.of("now", "list", "restore") : args[0].equalsIgnoreCase("firewall") ? Stream.of("allow", "block", "lock") : args[0].equalsIgnoreCase("optimize") ? Stream.of("apply", "undo") : args[0].equalsIgnoreCase("antibot") || args[0].equalsIgnoreCase("combat") ? Stream.of("on", "off") : args[0].equalsIgnoreCase("op") ? Stream.of("list", "approve", "revoke") : Stream.empty();
            case 3 -> args[0].equalsIgnoreCase("plugin") && args[1].equalsIgnoreCase("info") || args[0].equalsIgnoreCase("firewall")
                ? java.util.Arrays.stream(Bukkit.getPluginManager().getPlugins()).map(org.bukkit.plugin.Plugin::getName) : Stream.empty();
            default -> Stream.empty();
        };
        final String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.filter(option -> option.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }
}
