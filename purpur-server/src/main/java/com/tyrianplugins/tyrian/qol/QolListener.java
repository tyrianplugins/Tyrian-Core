package com.tyrianplugins.tyrian.qol;

import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.function.Predicate;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Door;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

@SuppressWarnings("UnstableApiUsage")
public final class QolListener implements Listener {

    private static final Sound WARNING = Sound.sound(Key.key("minecraft", "block.note_block.bass"), Sound.Source.MASTER, 1.0F, 0.6F);
    private static boolean doors;
    private static boolean refill;
    private static boolean durability;
    private static boolean deathLocation;

    /** True while we ask protection plugins about the second door. */
    private boolean asking;

    public static void reload() {
        doors = TyrianConfig.bool("qol.double-doors");
        refill = TyrianConfig.bool("qol.hotbar-refill");
        durability = TyrianConfig.bool("qol.durability-warning");
        deathLocation = TyrianConfig.bool("qol.death-location");
    }

    // ---- double doors ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDoor(final PlayerInteractEvent event) {
        final Block clicked = event.getClickedBlock();
        if (!doors || this.asking || clicked == null || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
            || event.useInteractedBlock() == Event.Result.DENY || clicked.getType() == Material.IRON_DOOR || !(clicked.getBlockData() instanceof final Door before)) {
            return;
        }
        final Player player = event.getPlayer();
        final Block door = lower(clicked, before);
        final Block partner = door.getRelative(partnerSide(before));
        if (!isPartner(before, door, partner)) {
            return;
        }
        // Look again after the click was handled, so we only follow a door that really moved.
        Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> {
            if (!(door.getBlockData() instanceof final Door after) || after.isOpen() == before.isOpen()
                || !isPartner(before, door, partner) || !this.mayUse(player, partner)) {
                return;
            }
            for (final Block half : new Block[]{partner, partner.getRelative(BlockFace.UP)}) {
                if (half.getBlockData() instanceof final Door data) {
                    data.setOpen(after.isOpen());
                    half.setBlockData(data, false);
                }
            }
        });
    }

    private static Block lower(final Block block, final Door data) {
        return data.getHalf() == Bisected.Half.TOP ? block.getRelative(BlockFace.DOWN) : block;
    }

    /** The other door is on the side away from the hinge. */
    static BlockFace partnerSide(final Door door) {
        final boolean left = door.getHinge() == Door.Hinge.LEFT;
        return switch (door.getFacing()) {
            case NORTH -> left ? BlockFace.EAST : BlockFace.WEST;
            case EAST -> left ? BlockFace.SOUTH : BlockFace.NORTH;
            case SOUTH -> left ? BlockFace.WEST : BlockFace.EAST;
            default -> left ? BlockFace.NORTH : BlockFace.SOUTH;
        };
    }

    private static boolean isPartner(final Door before, final Block door, final Block partner) {
        return partner.getType() == door.getType() && partner.getBlockData() instanceof final Door other && other.getHalf() == Bisected.Half.BOTTOM
            && other.getFacing() == before.getFacing() && other.getHinge() != before.getHinge() && other.isOpen() == before.isOpen();
    }

    private boolean mayUse(final Player player, final Block block) {
        this.asking = true;
        try {
            final PlayerInteractEvent event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.NORTH, EquipmentSlot.HAND);
            event.callEvent();
            return event.useInteractedBlock() != Event.Result.DENY;
        } finally {
            this.asking = false;
        }
    }

    // ---- hotbar refill ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(final BlockPlaceEvent event) {
        final ItemStack used = event.getItemInHand();
        if (refill && event.getHand() == EquipmentSlot.HAND && used.getAmount() == 1) {
            final ItemStack wanted = used.clone();
            refillNextTick(event.getPlayer(), wanted::isSimilar);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(final PlayerItemBreakEvent event) {
        final Material type = event.getBrokenItem().getType();
        // Broken armor also ends up here; only act when it was the held item.
        if (refill && event.getPlayer().getInventory().getItemInMainHand().getType() == type) {
            refillNextTick(event.getPlayer(), item -> item.getType() == type);
        }
    }

    private static void refillNextTick(final Player player, final Predicate<ItemStack> wanted) {
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        final int slot = player.getInventory().getHeldItemSlot();
        Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> {
            final PlayerInventory inventory = player.getInventory();
            final ItemStack held = inventory.getItem(slot);
            if (!player.isOnline() || player.isDead() || held != null && !held.isEmpty()) {
                return;
            }
            for (int from = 9; from < 36; from++) { // the hotbar itself stays as the player arranged it
                final ItemStack item = inventory.getItem(from);
                if (item != null && !item.isEmpty() && wanted.test(item)) {
                    final ItemStack moved = item.clone();
                    inventory.setItem(from, null);
                    inventory.setItem(slot, moved);
                    return;
                }
            }
        });
    }

    // ---- information ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemDamage(final PlayerItemDamageEvent event) {
        if (!durability || event.getDamage() <= 0) {
            return;
        }
        final ItemStack item = event.getItem();
        final Integer max = item.getData(DataComponentTypes.MAX_DAMAGE);
        final Integer damage = item.getData(DataComponentTypes.DAMAGE);
        if (max == null || damage == null) {
            return;
        }
        final int before = max - damage;
        final int left = before - event.getDamage();
        if (left <= 0 || !crosses(before, left, max / 10) && !crosses(before, left, max * 3 / 100)) {
            return;
        }
        event.getPlayer().sendActionBar(MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.durability-low"),
            Placeholder.component("item", item.effectiveName()), Placeholder.unparsed("left", String.valueOf(left))));
        event.getPlayer().playSound(WARNING);
    }

    static boolean crosses(final int before, final int left, final int threshold) {
        return before > threshold && left <= threshold;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(final PlayerDeathEvent event) {
        if (!deathLocation) {
            return;
        }
        final Location location = event.getEntity().getLocation();
        event.getEntity().sendMessage(MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.death-location"),
            Placeholder.unparsed("x", String.valueOf(location.getBlockX())), Placeholder.unparsed("y", String.valueOf(location.getBlockY())),
            Placeholder.unparsed("z", String.valueOf(location.getBlockZ())), Placeholder.component("world", Component.text(location.getWorld().getName()))));
    }
}
