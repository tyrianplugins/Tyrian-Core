package com.tyrianplugins.tyrian.staff;

import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import com.tyrianplugins.tyrian.security.Alerts;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;

/**
 * Compares what players own every few seconds. Things from chests, from the ground and from crafting blocks into
 * items have a source. Whatever else appears in large numbers was duplicated, or handed out by a command or plugin.
 */
public final class DupeWatch implements Listener, Runnable {

    enum Valuable {
        DIAMOND, NETHERITE, EMERALD, GOLDEN_APPLE, TOTEM, ELYTRA, NETHER_STAR, SHULKER_BOX;

        private int limit;

        String key() {
            return this.name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    private static final long WINDOW = 5 * 60_000L;
    private static boolean enabled;

    private final Map<UUID, Map<Valuable, Balance>> players = new HashMap<>();

    public static void reload() {
        enabled = TyrianConfig.bool("security.dupe-alert.enabled");
        for (final Valuable valuable : Valuable.values()) {
            valuable.limit = TyrianConfig.integer("security.dupe-alert.limits." + valuable.key(), 0, 1_000_000);
        }
    }

    // ---- counting ----

    /** Blocks count as the items they are made of, so crafting changes nothing. */
    private static void count(final ItemStack item, final Map<Valuable, Integer> into, final int depth) {
        if (item == null || item.isEmpty()) {
            return;
        }
        final int amount = item.getAmount();
        final Material type = item.getType();
        switch (type) {
            case DIAMOND -> into.merge(Valuable.DIAMOND, amount, Integer::sum);
            case DIAMOND_BLOCK -> into.merge(Valuable.DIAMOND, amount * 9, Integer::sum);
            case NETHERITE_INGOT -> into.merge(Valuable.NETHERITE, amount, Integer::sum);
            case NETHERITE_BLOCK -> into.merge(Valuable.NETHERITE, amount * 9, Integer::sum);
            case EMERALD -> into.merge(Valuable.EMERALD, amount, Integer::sum);
            case EMERALD_BLOCK -> into.merge(Valuable.EMERALD, amount * 9, Integer::sum);
            case ENCHANTED_GOLDEN_APPLE -> into.merge(Valuable.GOLDEN_APPLE, amount, Integer::sum);
            case TOTEM_OF_UNDYING -> into.merge(Valuable.TOTEM, amount, Integer::sum);
            case ELYTRA -> into.merge(Valuable.ELYTRA, amount, Integer::sum);
            case NETHER_STAR, BEACON -> into.merge(Valuable.NETHER_STAR, amount, Integer::sum);
            default -> {
                if (depth > 2) {
                    return;
                }
                if (Tag.SHULKER_BOXES.isTagged(type)) {
                    into.merge(Valuable.SHULKER_BOX, amount, Integer::sum);
                    if (item.getItemMeta() instanceof final BlockStateMeta meta && meta.hasBlockState() && meta.getBlockState() instanceof final ShulkerBox box) {
                        for (final ItemStack inside : box.getInventory().getContents()) {
                            count(inside, into, depth + 1);
                        }
                    }
                } else if (item.getItemMeta() instanceof final BundleMeta bundle) {
                    bundle.getItems().forEach(inside -> count(inside, into, depth + 1));
                }
            }
        }
    }

    private static Map<Valuable, Integer> count(final Iterable<ItemStack> items) {
        final Map<Valuable, Integer> result = new EnumMap<>(Valuable.class);
        items.forEach(item -> count(item, result, 0));
        return result;
    }

    private static Map<Valuable, Integer> own(final Player player) {
        final Map<Valuable, Integer> result = count(player.getInventory());
        count(player.getEnderChest()).forEach((valuable, amount) -> result.merge(valuable, amount, Integer::sum));
        count(player.getItemOnCursor(), result, 0);
        final Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getType() == InventoryType.CRAFTING) {
            count(top).forEach((valuable, amount) -> result.merge(valuable, amount, Integer::sum));
        }
        return result;
    }

    private static Map<Valuable, Integer> container(final Player player) {
        final Inventory top = player.getOpenInventory().getTopInventory();
        final InventoryType type = top.getType();
        return type == InventoryType.CRAFTING || type == InventoryType.CREATIVE || type == InventoryType.ENDER_CHEST ? Map.of() : count(top);
    }

    // ---- watching ----

    @Override
    public void run() {
        if (!enabled) {
            this.players.clear();
            return;
        }
        for (final Player player : Bukkit.getOnlinePlayers()) {
            this.check(player);
        }
    }

    private void check(final Player player) {
        final Map<Valuable, Balance> balances = this.players.get(player.getUniqueId());
        if (balances == null) {
            return; // still settling after joining or a world change
        }
        if (player.getGameMode() == GameMode.CREATIVE || player.hasPermission("tyrian.dupe.bypass")) {
            this.reset(player);
            return;
        }
        final Map<Valuable, Integer> own = own(player);
        final Map<Valuable, Integer> container = container(player);
        final long now = System.currentTimeMillis();
        for (final Valuable valuable : Valuable.values()) {
            final Balance balance = balances.get(valuable);
            final int gained = balance.update(own.getOrDefault(valuable, 0), container.getOrDefault(valuable, 0), now, WINDOW);
            if (valuable.limit > 0 && gained >= valuable.limit) {
                balance.forgive();
                Alerts.send("Possible dupe", player.getName() + " got " + gained + " " + valuable.key().replace('-', ' ') + " out of nowhere within 5 minutes and now owns "
                    + own.getOrDefault(valuable, 0) + ". At " + player.getWorld().getName() + " " + player.getLocation().getBlockX() + " " + player.getLocation().getBlockY() + " " + player.getLocation().getBlockZ()
                    + ". Harmless if a command, kit or shop gave them");
            }
        }
    }

    private void reset(final Player player) {
        final Map<Valuable, Integer> own = own(player);
        final Map<Valuable, Integer> container = container(player);
        final Map<Valuable, Balance> balances = this.players.computeIfAbsent(player.getUniqueId(), id -> new EnumMap<>(Valuable.class));
        for (final Valuable valuable : Valuable.values()) {
            balances.computeIfAbsent(valuable, key -> new Balance()).reset(own.getOrDefault(valuable, 0), container.getOrDefault(valuable, 0));
        }
    }

    /** Login and per-world inventory plugins swap everything shortly after these events. */
    private void resetSoon(final Player player) {
        this.players.remove(player.getUniqueId());
        Bukkit.getScheduler().runTaskLater(TyrianPlugin.INSTANCE, () -> {
            if (enabled && player.isOnline()) {
                this.reset(player);
            }
        }, 100L);
    }

    public void start() {
        Bukkit.getOnlinePlayers().forEach(this::resetSoon);
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        this.resetSoon(event.getPlayer());
    }

    @EventHandler
    public void onWorldChange(final PlayerChangedWorldEvent event) {
        this.resetSoon(event.getPlayer());
    }

    @EventHandler
    public void onQuit(final PlayerQuitEvent event) {
        this.players.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(final EntityPickupItemEvent event) {
        if (event.getEntity() instanceof final Player player && this.players.containsKey(player.getUniqueId())) {
            final ItemStack picked = event.getItem().getItemStack().clone();
            picked.setAmount(Math.max(0, picked.getAmount() - event.getRemaining()));
            final Map<Valuable, Integer> found = new EnumMap<>(Valuable.class);
            count(picked, found, 0);
            found.forEach((valuable, amount) -> this.players.get(player.getUniqueId()).get(valuable).explain(amount));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(final InventoryOpenEvent event) {
        if (event.getPlayer() instanceof final Player player && this.players.containsKey(player.getUniqueId())) {
            this.check(player); // settle everything that happened before
            final InventoryType type = event.getInventory().getType();
            final Map<Valuable, Integer> inside = type == InventoryType.ENDER_CHEST ? Map.of() : count(event.getInventory());
            this.players.get(player.getUniqueId()).forEach((valuable, balance) -> balance.container(inside.getOrDefault(valuable, 0)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(final InventoryCloseEvent event) {
        if (event.getPlayer() instanceof final Player player && this.players.containsKey(player.getUniqueId())) {
            this.check(player);
            this.players.get(player.getUniqueId()).values().forEach(balance -> balance.container(0));
        }
    }
}
