package com.tyrianplugins.tyrian.perf;

import com.tyrianplugins.tyrian.Messages;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

/**
 * Helps the players' own computers. What costs frames is the number of things a client has to draw, and the server
 * decides what it sends. Everyone gets a generous limit; /fps lets a player choose a stricter one for himself.
 * Hidden things still exist: items can be picked up, and they appear once there is room.
 */
public final class FpsMode extends Command implements Listener, Runnable {

    enum Level {
        OFF, MEDIUM, MAX;

        private int distance;
        private final Map<Kind, Integer> limits = new EnumMap<>(Kind.class);
    }

    enum Kind {
        ITEMS, ORBS, EXPLOSIVES, DECORATION;

        static Kind of(final Entity entity) {
            return switch (entity) {
                case final Item item -> ITEMS;
                case final ExperienceOrb orb -> ORBS;
                case final TNTPrimed tnt -> EXPLOSIVES;
                case final FallingBlock block -> EXPLOSIVES;
                case final ArmorStand stand -> DECORATION;
                case final ItemFrame frame -> DECORATION;
                case final Display display -> DECORATION;
                default -> null;
            };
        }
    }

    private static final NamespacedKey KEY = new NamespacedKey("tyrian", "fps");
    private static final double RANGE = 96;
    private static boolean enabled;

    private final Map<UUID, Level> chosen = new HashMap<>();
    private final Map<UUID, Set<UUID>> hidden = new HashMap<>();

    public FpsMode() {
        super("fps", "Draw less to get more frames per second", "/fps <off | medium | max>", List.of());
    }

    public static void reload() {
        enabled = TyrianConfig.bool("fps.enabled");
        for (final Level level : Level.values()) {
            final String path = "fps." + (level == Level.OFF ? "everyone" : level.name().toLowerCase(Locale.ROOT)) + ".";
            level.distance = level == Level.OFF ? -1 : TyrianConfig.integer(path + "view-distance", 2, 32);
            for (final Kind kind : Kind.values()) {
                level.limits.put(kind, TyrianConfig.integer(path + "max-" + kind.name().toLowerCase(Locale.ROOT), 0, 100_000));
            }
        }
    }

    // ---- command ----

    @Override
    public boolean execute(final @NotNull CommandSender sender, final @NotNull String label, final @NotNull String @NotNull [] args) {
        if (!(sender instanceof final Player player)) {
            sender.sendMessage("Only players can use this");
            return true;
        }
        if (!enabled) {
            player.sendMessage(Messages.get(player, "fps-disabled"));
            return true;
        }
        for (final Level level : Level.values()) {
            if (args.length == 1 && level.name().equalsIgnoreCase(args[0])) {
                player.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, level.name());
                this.apply(player, level);
                this.update(player);
                player.sendMessage(Messages.get(player, "fps-set", Placeholder.unparsed("mode", args[0].toLowerCase(Locale.ROOT))));
                return true;
            }
        }
        player.sendMessage(Messages.get(player, "fps-usage", Placeholder.unparsed("mode", this.levelOf(player).name().toLowerCase(Locale.ROOT))));
        return true;
    }

    @Override
    public @NotNull List<String> tabComplete(final @NotNull CommandSender sender, final @NotNull String alias, final @NotNull String @NotNull [] args) {
        return args.length == 1 ? List.of("off", "medium", "max").stream().filter(mode -> mode.startsWith(args[0].toLowerCase(Locale.ROOT))).toList() : List.of();
    }

    // ---- state ----

    private Level levelOf(final Player player) {
        return this.chosen.getOrDefault(player.getUniqueId(), Level.OFF);
    }

    private void apply(final Player player, final Level level) {
        final Level before = this.chosen.put(player.getUniqueId(), level);
        if (level != Level.OFF) {
            player.setSendViewDistance(level.distance);
        } else if (before != null && before != Level.OFF) {
            player.setSendViewDistance(-1);
        }
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        final String stored = event.getPlayer().getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if (enabled && stored != null) {
            for (final Level level : Level.values()) {
                if (level != Level.OFF && level.name().equals(stored)) {
                    this.apply(event.getPlayer(), level);
                }
            }
        }
    }

    @EventHandler
    public void onQuit(final PlayerQuitEvent event) {
        this.chosen.remove(event.getPlayer().getUniqueId());
        this.hidden.remove(event.getPlayer().getUniqueId());
    }

    // ---- limits ----

    /** Once per second. */
    @Override
    public void run() {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            this.update(player);
        }
    }

    private void update(final Player player) {
        final Set<UUID> before = this.hidden.getOrDefault(player.getUniqueId(), Set.of());
        final Map<Kind, List<Entity>> found = new EnumMap<>(Kind.class);
        final Level level = this.levelOf(player);
        if (enabled) {
            for (final Entity entity : player.getNearbyEntities(RANGE, RANGE, RANGE)) {
                final Kind kind = Kind.of(entity);
                if (kind != null) {
                    found.computeIfAbsent(kind, key -> new ArrayList<>()).add(entity);
                }
            }
        }

        final Set<UUID> now = new HashSet<>();
        final Location eye = player.getLocation();
        found.forEach((kind, entities) -> {
            final int limit = level.limits.getOrDefault(kind, Integer.MAX_VALUE);
            if (entities.size() > limit) {
                entities.sort(Comparator.comparingDouble(entity -> entity.getLocation().distanceSquared(eye)));
                for (final Entity entity : entities.subList(limit, entities.size())) {
                    now.add(entity.getUniqueId());
                    if (!before.contains(entity.getUniqueId())) {
                        player.hideEntity(TyrianPlugin.INSTANCE, entity);
                    }
                }
            }
        });
        for (final UUID id : before) {
            if (!now.contains(id)) {
                final Entity entity = Bukkit.getEntity(id);
                if (entity != null) {
                    player.showEntity(TyrianPlugin.INSTANCE, entity);
                }
            }
        }
        if (now.isEmpty()) {
            this.hidden.remove(player.getUniqueId());
        } else {
            this.hidden.put(player.getUniqueId(), now);
        }
    }

    /** Before a reload throws this object away. */
    public void showAll() {
        for (final Map.Entry<UUID, Set<UUID>> entry : this.hidden.entrySet()) {
            final Player player = Bukkit.getPlayer(entry.getKey());
            for (final UUID id : entry.getValue()) {
                final Entity entity = Bukkit.getEntity(id);
                if (player != null && entity != null) {
                    player.showEntity(TyrianPlugin.INSTANCE, entity);
                }
            }
        }
        this.hidden.clear();
    }
}
