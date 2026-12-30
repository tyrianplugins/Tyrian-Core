package com.tyrianplugins.tyrian.command;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import com.tyrianplugins.tyrian.Tyrian;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.combat.LegacyCombat;
import com.tyrianplugins.tyrian.perf.LoadGovernor;
import com.tyrianplugins.tyrian.security.Alerts;
import com.tyrianplugins.tyrian.security.OpGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.jetbrains.annotations.NotNull;

/** /tyrian status | reload | kb | testalert */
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
        super("tyrian", "Tyrian settings and status", "/tyrian <status | reload | kb | testalert>", List.of());
        for (final String name : List.of("tyrian.command", "tyrian.alerts", "tyrian.combat.bypass")) {
            if (Bukkit.getPluginManager().getPermission(name) == null) {
                Bukkit.getPluginManager().addPermission(new Permission(name, name.endsWith("bypass") ? PermissionDefault.FALSE : PermissionDefault.OP));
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
        line(sender, "Plugin scanner", TyrianConfig.bool("security.plugin-scanner.enabled") ? "on" : "off");
    }

    private void knockback(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            KNOCKBACK.forEach((key, vanilla) -> line(sender, key, TyrianConfig.decimal(KB + key, 0, 4) + " (1.8: " + vanilla + ")"));
            return;
        }
        final String key = args[1].toLowerCase(Locale.ROOT);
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
            sender.sendMessage(Component.text("Usage: /tyrian kb [reset | <" + String.join(" | ", KNOCKBACK.keySet()) + "> <value>]", NamedTextColor.RED));
            return;
        }
        TyrianConfig.save();
        LegacyCombat.reload();
        sender.sendMessage(Component.text("Knockback updated, active from the next hit", NamedTextColor.GREEN));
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
            case 1 -> Stream.of("status", "reload", "kb", "testalert");
            case 2 -> args[0].equalsIgnoreCase("kb") ? Stream.concat(KNOCKBACK.keySet().stream(), Stream.of("reset")) : Stream.empty();
            default -> Stream.empty();
        };
        final String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.filter(option -> option.startsWith(typed)).toList();
    }
}
