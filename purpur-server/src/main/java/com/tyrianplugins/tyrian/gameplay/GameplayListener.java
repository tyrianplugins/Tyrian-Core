package com.tyrianplugins.tyrian.gameplay;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import com.tyrianplugins.tyrian.TyrianConfig;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

public final class GameplayListener implements Listener {

    /** Crop -> the item that replants it. */
    private static final Map<Material, Material> CROPS = Map.of(
        Material.WHEAT, Material.WHEAT_SEEDS,
        Material.CARROTS, Material.CARROT,
        Material.POTATOES, Material.POTATO,
        Material.BEETROOTS, Material.BEETROOT_SEEDS,
        Material.NETHER_WART, Material.NETHER_WART
    );

    private static boolean soup;
    private static double soupHealth;
    private static boolean harvest;
    private static double headChance;

    public static void reload() {
        soup = TyrianConfig.bool("gameplay.soup-healing.enabled");
        soupHealth = TyrianConfig.decimal("gameplay.soup-healing.health", 0, 1024);
        harvest = TyrianConfig.bool("gameplay.right-click-harvest");
        headChance = TyrianConfig.decimal("gameplay.player-head-drop-chance", 0, 1);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onSoup(final PlayerInteractEvent event) {
        if (!soup || !event.getAction().isRightClick() || event.getHand() != EquipmentSlot.HAND
            || event.getMaterial() != Material.MUSHROOM_STEW || event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        final Player player = event.getPlayer();
        final AttributeInstance maximum = player.getAttribute(Attribute.MAX_HEALTH);
        final double max = maximum == null ? 20 : maximum.getValue();
        if (player.isDead() || player.getHealth() >= max) {
            return; // eat it normally
        }
        event.setCancelled(true);
        player.heal(soupHealth);
        if (player.getGameMode() != GameMode.CREATIVE) {
            player.getInventory().setItemInMainHand(new ItemStack(Material.BOWL));
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onHarvest(final PlayerInteractEvent event) {
        final Block block = event.getClickedBlock();
        if (!harvest || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || block == null
            || event.useInteractedBlock() == Event.Result.DENY || event.getMaterial() == Material.BONE_MEAL) {
            return;
        }
        final Material seed = CROPS.get(block.getType());
        final Player player = event.getPlayer();
        if (seed == null || !(block.getBlockData() instanceof final Ageable crop) || crop.getAge() < crop.getMaximumAge()
            || player.getGameMode() == GameMode.ADVENTURE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        // Ask protection plugins the same way as for a real break.
        if (!new BlockBreakEvent(block, player).callEvent()) {
            return;
        }
        event.setCancelled(true);
        boolean replantPaid = false;
        for (final ItemStack drop : block.getDrops(player.getInventory().getItemInMainHand(), player)) {
            if (!replantPaid && drop.getType() == seed) {
                drop.subtract();
                replantPaid = true;
            }
            if (!drop.isEmpty()) {
                block.getWorld().dropItemNaturally(block.getLocation(), drop);
            }
        }
        crop.setAge(0);
        block.setBlockData(crop);
        player.swingMainHand();
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(final PlayerDeathEvent event) {
        final Player victim = event.getEntity();
        final Player killer = victim.getKiller();
        if (headChance <= 0 || killer == null || killer.equals(victim) || ThreadLocalRandom.current().nextDouble() >= headChance) {
            return;
        }
        final ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        head.editMeta(SkullMeta.class, meta -> meta.setPlayerProfile(victim.getPlayerProfile()));
        event.getDrops().add(head);
    }
}
