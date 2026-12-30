package com.tyrianplugins.tyrian.budly;

import com.tyrianplugins.tyrian.TyrianConfig;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.jetbrains.annotations.NotNull;

public final class BuDlyCommand extends Command {

    private static final List<String> MODES = List.of("alert", "stop", "kick", "off");
    private final BuDly budly;

    public BuDlyCommand(final BuDly budly) {
        super("budly", "The BuDly anticheat", "/budly [player | alert | stop | kick | off]", List.of());
        this.budly = budly;
        permission("tyrian.budly", PermissionDefault.OP);
        permission("tyrian.budly.bypass", PermissionDefault.FALSE);
        this.setPermission("tyrian.budly");
    }

    private static void permission(final String name, final PermissionDefault value) {
        if (Bukkit.getPluginManager().getPermission(name) == null) {
            Bukkit.getPluginManager().addPermission(new Permission(name, value));
        }
    }

    @Override
    public boolean execute(final @NotNull CommandSender sender, final @NotNull String label, final @NotNull String @NotNull [] args) {
        if (!this.testPermission(sender)) {
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(Component.text("BuDly: " + BuDly.describe(), NamedTextColor.LIGHT_PURPLE));
            final List<String> suspects = this.budly.suspects();
            sender.sendMessage(Component.text(suspects.isEmpty() ? "Nobody is suspicious" : "Suspicious: " + String.join(", ", suspects), NamedTextColor.GRAY));
            sender.sendMessage(Component.text(this.getUsage(), NamedTextColor.GRAY));
            return true;
        }
        final Player player = Bukkit.getPlayerExact(args[0]);
        if (player != null) {
            final List<String> report = this.budly.report(player);
            sender.sendMessage(Component.text("BuDly: " + player.getName(), NamedTextColor.LIGHT_PURPLE));
            (report == null ? List.of("Not watched (Bedrock player)") : report).forEach(line -> sender.sendMessage(Component.text(line, NamedTextColor.GRAY)));
            return true;
        }
        final String mode = args[0].toLowerCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            sender.sendMessage(Component.text("No such player. Usage: " + this.getUsage(), NamedTextColor.RED));
            return true;
        }
        TyrianConfig.set("budly.enabled", !mode.equals("off"));
        if (!mode.equals("off")) {
            TyrianConfig.set("budly.action", mode);
        }
        TyrianConfig.save();
        BuDly.reload();
        sender.sendMessage(Component.text("BuDly: " + BuDly.describe(), NamedTextColor.GREEN));
        return true;
    }

    @Override
    public @NotNull List<String> tabComplete(final @NotNull CommandSender sender, final @NotNull String alias, final @NotNull String @NotNull [] args) {
        if (args.length != 1 || !this.testPermissionSilent(sender)) {
            return List.of();
        }
        final String typed = args[0].toLowerCase(Locale.ROOT);
        return Stream.concat(Bukkit.getOnlinePlayers().stream().map(Player::getName), MODES.stream()).filter(option -> option.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }
}
