package com.tyrianplugins.tyrian.combat;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.tyrianplugins.tyrian.TyrianConfig;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Settings of the 1.8 combat module plus the hooks called from the patched attack code. */
public final class LegacyCombat {

    /** Immutable, so a reload swaps every value at once. */
    public record Settings(
        boolean enabled, List<String> legacyWorlds, List<String> modernWorlds,
        boolean cooldown, boolean sweep, boolean sounds, boolean sprintCrits, int noDamageTicks,
        boolean weaponDamage, boolean sharpness, boolean strength, boolean armor, boolean regeneration,
        boolean pearlCooldown, boolean projectileKnockback, boolean swordBlock, double blockReduction,
        boolean knockback, double friction, double horizontal, double vertical, double verticalLimit,
        double extraHorizontal, double extraVertical
    ) {
    }

    private static final Map<String, Boolean> WORLDS = new ConcurrentHashMap<>();
    private static final Map<Material, Double> WEAPON_DELTA = new ConcurrentHashMap<>();
    private static volatile Settings settings;

    private LegacyCombat() {
    }

    public static void reload() {
        final String c = "combat.legacy.";
        final String kb = c + "knockback.";
        settings = new Settings(
            TyrianConfig.bool(c + "enabled"), TyrianConfig.names("combat.legacy-worlds"), TyrianConfig.names("combat.modern-worlds"),
            TyrianConfig.bool(c + "attack-cooldown"), TyrianConfig.bool(c + "sweep-attacks"), TyrianConfig.bool(c + "attack-sounds"),
            TyrianConfig.bool(c + "sprint-criticals"), TyrianConfig.integer(c + "max-no-damage-ticks", 0, 200),
            TyrianConfig.bool(c + "weapon-damage"), TyrianConfig.bool(c + "sharpness"), TyrianConfig.bool(c + "strength-potions"),
            TyrianConfig.bool(c + "armor"), TyrianConfig.bool(c + "regeneration"), TyrianConfig.bool(c + "ender-pearl-cooldown"),
            TyrianConfig.bool(c + "projectile-knockback"),
            TyrianConfig.bool(c + "sword-blocking.enabled"), TyrianConfig.decimal(c + "sword-blocking.reduction", 0, 1),
            TyrianConfig.bool(kb + "enabled"), TyrianConfig.decimal(kb + "friction", 0, 1),
            TyrianConfig.decimal(kb + "horizontal", 0, 4), TyrianConfig.decimal(kb + "vertical", 0, 4),
            TyrianConfig.decimal(kb + "vertical-limit", 0, 4),
            TyrianConfig.decimal(kb + "extra-horizontal", 0, 4), TyrianConfig.decimal(kb + "extra-vertical", 0, 4)
        );
        WORLDS.clear();
    }

    public static Settings settings() {
        if (settings == null) {
            reload();
        }
        return settings;
    }

    public static boolean enabled() {
        return settings().enabled();
    }

    public static boolean activeIn(final String world) {
        final Settings s = settings();
        return s.enabled() && WORLDS.computeIfAbsent(world, name -> {
            final String key = name.toLowerCase(Locale.ROOT);
            return !s.modernWorlds().contains(key) && (s.legacyWorlds().contains("*") || s.legacyWorlds().contains(key));
        });
    }

    public static boolean active(final Entity entity) {
        return enabled() && activeIn(entity.getWorld().getName());
    }

    // ---- hooks in Player#attack ----

    /** Weapon damage before enchantments and criticals. */
    public static float baseDamage(final HumanEntity player, final float modern) {
        final Settings s = settings();
        float damage = modern;
        if (s.weaponDamage()) {
            final ItemStack item = player.getInventory().getItemInMainHand();
            // An item with its own attribute modifiers was balanced on purpose; leave it alone.
            if (!item.isEmpty() && !(item.hasItemMeta() && item.getItemMeta().hasAttributeModifiers())) {
                damage += (float) weaponDelta(item.getType());
            }
        }
        if (s.strength()) {
            final PotionEffect effect = player.getPotionEffect(PotionEffectType.STRENGTH);
            if (effect != null) {
                damage = LegacyMath.strength(damage, effect.getAmplifier() + 1);
            }
        }
        return Math.max(0.0F, damage);
    }

    /** Extra damage from enchantments. */
    public static float enchantDamage(final HumanEntity player, final float modern) {
        if (!settings().sharpness()) {
            return modern;
        }
        return LegacyMath.sharpness(modern, player.getInventory().getItemInMainHand().getEnchantmentLevel(Enchantment.SHARPNESS));
    }

    /** True if 1.8 would have allowed a critical although the player sprints. Movement checks stay in the caller. */
    public static boolean sprintCriticals() {
        return settings().sprintCrits();
    }

    public static boolean noSweep() {
        return !settings().sweep();
    }

    public static boolean muteAttackSounds(final HumanEntity player) {
        return !settings().sounds() && active(player);
    }

    /** 1.8 damage minus modern damage. The modern value is read from the game, so data changes are respected. */
    private static double weaponDelta(final Material material) {
        return WEAPON_DELTA.computeIfAbsent(material, type -> {
            final double legacy = LegacyMath.weaponDamage(type.name());
            if (legacy < 0) {
                return 0.0;
            }
            double modern = 1.0;
            for (final AttributeModifier modifier : type.getDefaultAttributeModifiers(EquipmentSlot.HAND).get(Attribute.ATTACK_DAMAGE)) {
                if (modifier.getOperation() == AttributeModifier.Operation.ADD_NUMBER) {
                    modern += modifier.getAmount();
                }
            }
            return legacy - modern;
        });
    }
}
