package com.tyrianplugins.tyrian.combat;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import io.papermc.paper.event.player.PlayerItemCooldownEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Egg;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Snowball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;

/** The parts of 1.8 combat that do not need a patch in the attack code. */
@SuppressWarnings({"UnstableApiUsage", "deprecation"})
public final class CombatListener implements Listener {

    private static final NamespacedKey ATTACK_SPEED = new NamespacedKey("tyrian", "legacy_attack_speed");
    /** Doubles as our marker: nothing else uses a block animation with this duration. */
    private static final float BLOCK_SECONDS = 72000.0F;
    private static final int VANILLA_NO_DAMAGE_TICKS = 20;
    private static final int VANILLA_REGEN = 10;
    private static final int LEGACY_REGEN = 80;
    /** Players whose no-damage ticks and regeneration we changed, so that other plugins' values are not reset. */
    private static final Set<UUID> CHANGED = new HashSet<>();

    // ---- per-player state ----

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(final PlayerJoinEvent event) {
        refresh(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onWorldChange(final PlayerChangedWorldEvent event) {
        refresh(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRespawn(final PlayerPostRespawnEvent event) {
        refresh(event.getPlayer());
    }

    @EventHandler
    public void onQuit(final PlayerQuitEvent event) {
        CHANGED.remove(event.getPlayer().getUniqueId());
    }

    public static void refresh(final Player player) {
        final LegacyCombat.Settings s = LegacyCombat.settings();
        final boolean active = LegacyCombat.active(player);

        final AttributeInstance speed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (speed != null) {
            speed.removeModifier(ATTACK_SPEED);
            if (active && !s.cooldown()) {
                // Transient: never written to the player file, so removing Tyrian leaves nothing behind.
                speed.addTransientModifier(new AttributeModifier(ATTACK_SPEED, 1000.0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
            }
        }

        if (active) {
            player.setMaximumNoDamageTicks(s.noDamageTicks());
            player.setSaturatedRegenRate(s.regeneration() ? LEGACY_REGEN : VANILLA_REGEN);
            CHANGED.add(player.getUniqueId());
        } else if (CHANGED.remove(player.getUniqueId())) {
            player.setMaximumNoDamageTicks(VANILLA_NO_DAMAGE_TICKS);
            player.setSaturatedRegenRate(VANILLA_REGEN);
        }

        final boolean block = active && s.swordBlock();
        if (!block && player.isHandRaised() && isBlockSword(player.getActiveItem())) {
            player.clearActiveItem(); // stop a block that is going on right now
        }
        for (final ItemStack item : player.getInventory().getContents()) {
            updateSword(item, block);
        }
    }

    // ---- sword blocking ----

    @EventHandler
    public void onSlotChange(final PlayerInventorySlotChangeEvent event) {
        if (!Tag.ITEMS_SWORDS.isTagged(event.getNewItemStack().getType())) {
            return;
        }
        // The event carries copies, so edit the real stack in the inventory.
        updateSword(event.getPlayer().getInventory().getItem(event.getSlot()), LegacyCombat.settings().swordBlock() && LegacyCombat.active(event.getPlayer()));
    }

    @EventHandler
    public void onConsume(final PlayerItemConsumeEvent event) {
        if (isBlockSword(event.getItem())) {
            event.setCancelled(true); // holding block for 20 hours must not eat the sword
        }
    }

    private static void updateSword(final ItemStack item, final boolean block) {
        if (item == null || !Tag.ITEMS_SWORDS.isTagged(item.getType())) {
            return;
        }
        if (block) {
            if (!item.hasData(DataComponentTypes.CONSUMABLE)) {
                item.setData(DataComponentTypes.CONSUMABLE, Consumable.consumable()
                    .consumeSeconds(BLOCK_SECONDS).animation(ItemUseAnimation.BLOCK).hasConsumeParticles(false).build());
            }
        } else if (isBlockSword(item)) {
            item.resetData(DataComponentTypes.CONSUMABLE);
        }
    }

    private static boolean isBlockSword(final ItemStack item) {
        if (item == null || !Tag.ITEMS_SWORDS.isTagged(item.getType())) {
            return false;
        }
        final Consumable consumable = item.getData(DataComponentTypes.CONSUMABLE);
        return consumable != null && consumable.animation() == ItemUseAnimation.BLOCK && consumable.consumeSeconds() == BLOCK_SECONDS;
    }

    // ---- damage ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSweep(final EntityDamageByEntityEvent event) {
        if (event.getCause() == DamageCause.ENTITY_SWEEP_ATTACK && LegacyCombat.noSweep() && LegacyCombat.active(event.getDamager())) {
            event.setCancelled(true);
        }
    }

    /**
     * Rebuilds the damage chain with 1.8 armor and sword blocking.
     * <p>
     * The blocked share is folded into the armor step on purpose: Paper treats a negative BLOCKING modifier as a
     * shield block, which would remove knockback and the hurt animation from every blocked hit.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(final EntityDamageEvent event) {
        if (!(event.getEntity() instanceof final Player victim) || !LegacyCombat.active(victim) || !event.isApplicable(DamageModifier.ARMOR)) {
            return; // living entities always have armor, resistance, magic and absorption steps
        }
        final LegacyCombat.Settings s = LegacyCombat.settings();
        final double armor = event.getDamage(DamageModifier.ARMOR);
        final boolean legacyArmor = s.armor() && armor < 0; // 0 = unarmored, or a source that ignores armor
        final boolean blocking = s.swordBlock() && isBlockable(event) && victim.isHandRaised() && isBlockSword(victim.getActiveItem());
        if (!legacyArmor && !blocking) {
            return;
        }

        double before = 0;
        for (final DamageModifier modifier : new DamageModifier[]{DamageModifier.BASE, DamageModifier.INVULNERABILITY_REDUCTION, DamageModifier.FREEZING, DamageModifier.HARD_HAT, DamageModifier.BLOCKING}) {
            before += value(event, modifier);
        }
        if (before <= 0) {
            return;
        }

        final AttributeInstance points = victim.getAttribute(Attribute.ARMOR);
        final LegacyMath.Steps steps = LegacyMath.rebuild(before,
            new LegacyMath.Steps(armor, value(event, DamageModifier.RESISTANCE), value(event, DamageModifier.MAGIC), 0),
            blocking ? s.blockReduction() : 0, legacyArmor && points != null ? points.getValue() : -1, victim.getAbsorptionAmount());
        event.setDamage(DamageModifier.ARMOR, steps.armor());
        event.setDamage(DamageModifier.RESISTANCE, steps.resistance());
        event.setDamage(DamageModifier.MAGIC, steps.magic());
        event.setDamage(DamageModifier.ABSORPTION, steps.absorption());
    }

    private static double value(final EntityDamageEvent event, final DamageModifier modifier) {
        return event.isApplicable(modifier) ? event.getDamage(modifier) : 0;
    }

    private static boolean isBlockable(final EntityDamageEvent event) {
        return switch (event.getCause()) {
            case ENTITY_ATTACK, ENTITY_SWEEP_ATTACK, PROJECTILE, ENTITY_EXPLOSION, BLOCK_EXPLOSION -> true;
            default -> false;
        };
    }

    // ---- projectiles ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProjectileHit(final ProjectileHitEvent event) {
        final Projectile projectile = event.getEntity();
        if (!(event.getHitEntity() instanceof final Player victim) || !(projectile.getShooter() instanceof final LivingEntity shooter)
            || shooter.equals(victim) || !(projectile instanceof FishHook || projectile instanceof Snowball || projectile instanceof Egg)
            || !LegacyCombat.settings().projectileKnockback() || !LegacyCombat.active(victim)) {
            return;
        }
        // Vanilla ignores hits for 0 damage on players. A harmless non-zero hit triggers knockback, the hurt
        // animation, PvP checks and protection plugins exactly like any other attack.
        victim.damage(0.0001, DamageSource.builder(DamageType.THROWN).withCausingEntity(shooter).withDirectEntity(projectile).build());
    }

    @EventHandler(ignoreCancelled = true)
    public void onItemCooldown(final PlayerItemCooldownEvent event) {
        if (event.getType() == Material.ENDER_PEARL && !LegacyCombat.settings().pearlCooldown() && LegacyCombat.active(event.getPlayer())) {
            event.setCancelled(true);
        }
    }
}
