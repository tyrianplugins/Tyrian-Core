package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;

/**
 * Collects evidence against plugins. A plugin that crosses the limit is cut off at once, and in the next tick
 * it is disabled, its jar is quarantined and what it did is undone.
 */
public final class Containment {

    /** Each kind counts once per plugin, on top of the points from the jar scan. */
    enum Evidence {
        UNAPPROVED_OP(7), WILDCARD(7), SELF_APPROVAL(10), MALWARE_HOST(10), PROCESS(5), IP_LOOKUP(2), BARE_ADDRESS(2);

        private final int points;

        Evidence(final int points) {
            this.points = points;
        }
    }

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final int REMEMBERED = 200;
    private static final Map<String, Set<Evidence>> EVIDENCE = new ConcurrentHashMap<>();
    private static final Set<String> CONTAINED = ConcurrentHashMap.newKeySet();
    /** What plugins did through the console, newest first. */
    private static final Map<String, Deque<String>> COMMANDS = new ConcurrentHashMap<>();
    private static final Map<String, Set<UUID>> OPERATORS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> PENDING = new ConcurrentHashMap<>();
    private static volatile boolean enabled = true;
    private static volatile int limit = 10;
    private static volatile List<String> trusted = List.of();

    private Containment() {
    }

    public static void reload() {
        enabled = TyrianConfig.bool("security.containment.enabled");
        limit = TyrianConfig.integer("security.containment.score", 1, 1000);
        trusted = TyrianConfig.names("security.trusted-plugins");
    }

    static boolean trusted(final String plugin) {
        return trusted.contains(plugin.toLowerCase(Locale.ROOT));
    }

    static boolean contained(final String plugin) {
        return CONTAINED.contains(plugin);
    }

    static void report(final String plugin, final Evidence evidence) {
        if (trusted(plugin)) {
            return;
        }
        final Set<Evidence> found = EVIDENCE.computeIfAbsent(plugin, name -> java.util.Collections.synchronizedSet(EnumSet.noneOf(Evidence.class)));
        found.add(evidence);
        if (!enabled) {
            return;
        }
        final int score = score(PluginScanner.scoreOf(plugin), found);
        if (score >= limit && CONTAINED.add(plugin)) {
            if (Bukkit.getServer() == null) {
                PENDING.put(plugin, score); // still booting, see start()
            } else {
                // Not from inside the plugin's own call: disabling it there would pull the floor from under it.
                Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> contain(plugin, score));
            }
        }
    }

    /** A plugin used the console to approve an operator. Nothing legitimate does that. */
    public static void reportSelfApproval(final String plugin) {
        report(plugin, Evidence.SELF_APPROVAL);
    }

    /** Deals with plugins that were caught before the server existed. */
    public static void start() {
        PENDING.forEach((plugin, score) -> Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> contain(plugin, score)));
        PENDING.clear();
    }

    static List<String> describe(final String plugin) {
        final List<String> lines = new ArrayList<>();
        final Set<Evidence> found = EVIDENCE.get(plugin);
        lines.add("State: " + (contained(plugin) ? "contained" : trusted(plugin) ? "trusted, not checked" : "watched"));
        if (found != null) {
            synchronized (found) {
                found.forEach(kind -> lines.add("Caught: " + kind.name().toLowerCase(Locale.ROOT).replace('_', ' ') + " (+" + kind.points + ")"));
            }
        }
        final int operators = OPERATORS.getOrDefault(plugin, Set.of()).size();
        if (operators > 0) {
            lines.add("Gave operator to " + operators + " approved players");
        }
        final Deque<String> commands = COMMANDS.get(plugin);
        if (commands != null) {
            lines.add("Commands as console: " + commands.size() + (commands.size() == REMEMBERED ? " or more" : "") + ", last: " + String.join(" | ", commands.stream().limit(5).toList()));
        }
        return lines;
    }

    static int points(final String plugin) {
        final Set<Evidence> found = EVIDENCE.get(plugin);
        return score(PluginScanner.scoreOf(plugin), found == null ? EnumSet.noneOf(Evidence.class) : found);
    }

    static int limit() {
        return limit;
    }

    static int score(final int jarScore, final Set<Evidence> evidence) {
        synchronized (evidence) {
            return jarScore + evidence.stream().mapToInt(kind -> kind.points).sum();
        }
    }

    static void rememberCommand(final String plugin, final String command) {
        final Deque<String> commands = COMMANDS.computeIfAbsent(plugin, name -> new ArrayDeque<>());
        commands.addFirst(command.trim());
        if (commands.size() > REMEMBERED) {
            commands.removeLast();
        }
    }

    static void rememberOperator(final String plugin, final String key) {
        try {
            OPERATORS.computeIfAbsent(plugin, name -> ConcurrentHashMap.newKeySet()).add(UUID.fromString(key));
        } catch (final IllegalArgumentException ignored) {
            // not a player
        }
    }

    // ---- main thread ----

    private static void contain(final String name, final int score) {
        final List<String> done = new ArrayList<>();
        final Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        if (plugin != null) {
            undoPermissions(plugin, done);
            try {
                Bukkit.getPluginManager().disablePlugin(plugin);
                done.add("disabled the plugin");
            } catch (final RuntimeException ex) {
                LOGGER.error("Could not disable {}", name, ex);
            }
        }
        undoOperators(name, done);
        undoCommands(name, done);
        try {
            final Path jar = PluginScanner.quarantine(name);
            if (jar != null) {
                done.add("moved its jar to " + jar);
            }
            for (final String restored : PluginScanner.restoreTampered()) {
                done.add("restored " + restored + ", which had been changed");
            }
        } catch (final IOException ex) {
            LOGGER.error("Could not quarantine {}. Delete its jar yourself before the next start", name, ex);
            done.add("could NOT move its jar, delete it yourself");
        }
        Alerts.send("Backdoor contained", name + " (score " + score + ", " + EVIDENCE.get(name) + "): " + String.join("; ", done)
            + ". If this was a mistake: tyrian plugin restore " + name + ", then add it to security.trusted-plugins");
    }

    private static void undoPermissions(final Plugin plugin, final List<String> done) {
        int removed = 0;
        for (final Player player : Bukkit.getOnlinePlayers()) {
            final List<PermissionAttachment> attachments = player.getEffectivePermissions().stream().map(PermissionAttachmentInfo::getAttachment)
                .filter(attachment -> attachment != null && attachment.getPlugin() == plugin).distinct().toList();
            attachments.forEach(player::removeAttachment);
            removed += attachments.size();
        }
        if (removed > 0) {
            done.add("removed " + removed + " permission grants");
        }
    }

    private static void undoOperators(final String name, final List<String> done) {
        for (final UUID id : OPERATORS.getOrDefault(name, Set.of())) {
            final OfflinePlayer player = Bukkit.getOfflinePlayer(id);
            if (player.isOp()) {
                player.setOp(false);
                done.add("removed operator from " + (player.getName() == null ? id : player.getName()));
            }
        }
    }

    private static void undoCommands(final String name, final List<String> done) {
        for (final String command : COMMANDS.getOrDefault(name, new ArrayDeque<>())) {
            final String inverse = inverse(command);
            if (inverse != null) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), inverse);
                done.add("undid \"" + command + "\"");
            }
        }
    }

    private static final Pattern WHITELIST = Pattern.compile("(?:minecraft:)?whitelist (add|remove) (\\S+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LUCKPERMS = Pattern.compile("(?:luckperms:)?(?:lp|luckperms|perms?|permissions?) (user|group) (\\S+) (permission set|parent add) (\\S+).*", Pattern.CASE_INSENSITIVE);
    private static final Pattern BAN = Pattern.compile("(?:minecraft:)?(ban|ban-ip) (\\S+).*", Pattern.CASE_INSENSITIVE);

    /** The command that undoes another one, or null if there is none. */
    static String inverse(final String command) {
        final String text = command.trim().replaceAll("\\s+", " ").replaceFirst("^/", "");
        final Matcher whitelist = WHITELIST.matcher(text);
        if (whitelist.matches()) {
            return "minecraft:whitelist " + (whitelist.group(1).equalsIgnoreCase("add") ? "remove " : "add ") + whitelist.group(2);
        }
        final Matcher luckPerms = LUCKPERMS.matcher(text);
        if (luckPerms.matches()) {
            return "lp " + luckPerms.group(1) + " " + luckPerms.group(2) + (luckPerms.group(3).equalsIgnoreCase("parent add") ? " parent remove " : " permission unset ") + luckPerms.group(4);
        }
        final Matcher ban = BAN.matcher(text);
        return ban.matches() ? "minecraft:" + (ban.group(1).equalsIgnoreCase("ban") ? "pardon " : "pardon-ip ") + ban.group(2) : null;
    }
}
