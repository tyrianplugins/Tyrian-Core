package com.tyrianplugins.tyrian.staff;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import com.tyrianplugins.tyrian.security.Alerts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.command.ConsoleCommandSender;
import org.slf4j.Logger;

/** Who of the staff ran which command. Goes to logs/tyrian-staff.log and, a few seconds later, to Discord. */
public final class StaffLog implements Listener {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path FILE = Path.of("logs", "tyrian-staff.log");
    /** Can contain passwords. Not even a setting may put these into a log. */
    private static final Set<String> SECRET = Set.of("login", "l", "log", "register", "reg", "changepassword", "changepass", "cp", "unregister", "unreg", "authme", "nlogin", "premium", "2fa", "totp", "email", "recovery");

    private static boolean enabled;
    private static boolean console;
    private static boolean discord;
    private static List<String> ignored = List.of();

    private final List<String> waiting = new ArrayList<>();

    public static void reload() {
        enabled = TyrianConfig.bool("security.staff-log.enabled");
        console = TyrianConfig.bool("security.staff-log.console");
        discord = TyrianConfig.bool("security.staff-log.discord");
        ignored = TyrianConfig.names("security.staff-log.ignored-commands");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayer(final PlayerCommandPreprocessEvent event) {
        final Player player = event.getPlayer();
        if (player.isOp() || player.hasPermission("tyrian.staff")) {
            this.add(player.getName(), event.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsole(final ServerCommandEvent event) {
        final CommandSender sender = event.getSender();
        if (console && (event instanceof RemoteServerCommandEvent || sender instanceof ConsoleCommandSender)) {
            this.add(event instanceof RemoteServerCommandEvent ? "RCON" : "Console", event.getCommand());
        }
    }

    static String label(final String command) {
        String label = command.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (label.startsWith("/")) {
            label = label.substring(1);
        }
        return label.substring(label.indexOf(':') + 1);
    }

    static boolean isSecret(final String command) {
        return SECRET.contains(label(command));
    }

    private void add(final String who, final String command) {
        final String label = label(command);
        if (!enabled || label.isEmpty() || isSecret(command) || ignored.contains(label)) {
            return;
        }
        final String text = command.trim().replaceAll("\\p{Cntrl}", " ");
        this.waiting.add(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + who + ": " + (text.startsWith("/") ? text : "/" + text));
    }

    /** Every few seconds, so a busy moderator does not run into Discord's limits. */
    public void flush(final boolean now) {
        if (this.waiting.isEmpty()) {
            return;
        }
        final List<String> lines = List.copyOf(this.waiting);
        this.waiting.clear();
        if (discord) {
            Alerts.staff(lines);
        }
        final Runnable write = () -> {
            synchronized (StaffLog.class) {
                try {
                    Files.createDirectories(FILE.getParent());
                    Files.write(FILE, lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (final IOException ex) {
                    LOGGER.error("Could not write {}", FILE, ex);
                }
            }
        };
        if (now) {
            write.run();
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(TyrianPlugin.INSTANCE, write);
        }
    }
}
