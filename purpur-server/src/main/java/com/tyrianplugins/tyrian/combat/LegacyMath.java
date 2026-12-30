package com.tyrianplugins.tyrian.combat;

/** The 1.8 combat formulas. Plain numbers only, so they can be tested without a server. */
public final class LegacyMath {

    private LegacyMath() {
    }

    /** Damage left after blocking with a sword: 1.8 used (damage + 1) / 2, which is reduction 0.5. */
    public static double afterSwordBlock(final double damage, final double reduction) {
        return damage <= 1.0 ? damage : damage - (damage - 1.0) * reduction;
    }

    /** Damage left after armor: a flat 4% per armor point, at most 20 points. */
    public static double afterArmor(final double damage, final double armorPoints) {
        return damage * (1.0 - Math.clamp(armorPoints, 0.0, 20.0) * 0.04);
    }

    /** The steps of a damage event after the raw damage. All values are changes, so reductions are negative. */
    public record Steps(double armor, double resistance, double magic, double absorption) {
    }

    /**
     * Rebuilds the damage steps with 1.8 armor and sword blocking. Resistance and protection enchantments keep
     * the share of the damage they had before.
     *
     * @param before      damage that reaches the armor step
     * @param old         the steps the modern formulas produced
     * @param blocked     share blocked by a sword, or 0
     * @param armorPoints armor points for the 1.8 formula, or negative to keep the modern armor share
     * @param absorption  absorption health of the victim
     */
    public static Steps rebuild(final double before, final Steps old, final double blocked, final double armorPoints, final double absorption) {
        final double unblocked = afterSwordBlock(before, blocked);
        final double afterArmor = armorPoints >= 0 ? afterArmor(unblocked, armorPoints) : unblocked * ((before + old.armor) / before);
        final double oldAfterArmor = before + old.armor;
        final double resistance = share(old.resistance, oldAfterArmor) * afterArmor;
        final double magic = share(old.magic, oldAfterArmor + old.resistance) * (afterArmor + resistance);
        final double left = Math.max(0, afterArmor + resistance + magic);
        return new Steps(afterArmor - before, resistance, magic, -Math.min(left, absorption));
    }

    private static double share(final double change, final double of) {
        return of > 0 ? change / of : 0;
    }

    /** Replaces the modern Sharpness bonus (0.5 * level + 0.5) inside an enchantment bonus with 1.25 * level. */
    public static float sharpness(final float modernBonus, final int level) {
        return level <= 0 ? modernBonus : modernBonus - (0.5F * level + 0.5F) + 1.25F * level;
    }

    /** Replaces the modern Strength bonus (+3 per level) with +130% per level. */
    public static float strength(final float damage, final int level) {
        return level <= 0 ? damage : (damage - 3.0F * level) * (1.0F + 1.3F * level);
    }

    /** Total 1.8 attack damage (including the base 1) of an item, or -1 if 1.8 had no special value. */
    public static double weaponDamage(final String material) {
        final int split = material.lastIndexOf('_');
        if (split < 0) {
            return -1;
        }
        final int tier = switch (material.substring(0, split)) {
            case "WOODEN", "GOLDEN" -> 0;
            case "STONE", "COPPER" -> 1;
            case "IRON" -> 2;
            case "DIAMOND" -> 3;
            case "NETHERITE" -> 4;
            default -> -1;
        };
        if (tier < 0) {
            return -1;
        }
        return switch (material.substring(split + 1)) {
            case "SWORD" -> 5 + tier;
            case "AXE" -> 4 + tier;
            case "PICKAXE" -> 3 + tier;
            case "SHOVEL" -> 2 + tier;
            default -> -1;
        };
    }

    /**
     * Velocity after a normal hit.
     *
     * @param velocity  victim velocity (x, y, z)
     * @param dirX      normalized direction from victim to attacker
     * @param dirZ      normalized direction from victim to attacker
     * @param resist    1 = no knockback resistance, 0 = immune
     */
    public static double[] baseKnockback(final double[] velocity, final double dirX, final double dirZ, final double resist,
                                         final double friction, final double horizontal, final double vertical, final double limit) {
        return new double[]{
            velocity[0] * friction - dirX * horizontal * resist,
            Math.min(limit, velocity[1] * friction + vertical * resist),
            velocity[2] * friction - dirZ * horizontal * resist
        };
    }

    /**
     * Velocity after the additional push of sprint hits and the Knockback enchantment.
     *
     * @param strength vanilla strength, 0.5 per level
     */
    public static double[] extraKnockback(final double[] velocity, final double dirX, final double dirZ, final double strength,
                                          final double horizontal, final double vertical) {
        final double levels = strength / 0.5;
        return new double[]{
            velocity[0] - dirX * horizontal * levels,
            velocity[1] + vertical,
            velocity[2] - dirZ * horizontal * levels
        };
    }
}
