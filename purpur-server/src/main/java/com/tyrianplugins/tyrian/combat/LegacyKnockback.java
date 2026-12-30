package com.tyrianplugins.tyrian.combat;

import io.papermc.paper.event.entity.EntityKnockbackEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** Called from LivingEntity#knockback, before Paper's knockback event, so plugins still see and change the result. */
public final class LegacyKnockback {

    /** Set by Player#causeExtraKnockback around its call. Entities only tick on the main thread. */
    public static boolean extra;

    private LegacyKnockback() {
    }

    /**
     * @param strength strength after knockback resistance
     * @param vanilla  what the modern formula produced
     */
    public static Vec3 compute(final LivingEntity victim, final Entity attacker, final EntityKnockbackEvent.Cause cause,
                               final double strength, final double x, final double z, final Vec3 velocity, final Vec3 vanilla) {
        if (attacker == null || cause != EntityKnockbackEvent.Cause.ENTITY_ATTACK || strength <= 0.0 || !(victim instanceof Player)) {
            return vanilla;
        }
        final LegacyCombat.Settings s = LegacyCombat.settings();
        if (!s.knockback() || !LegacyCombat.active(victim.getBukkitEntity())) {
            return vanilla;
        }

        final double length = Math.sqrt(x * x + z * z);
        final double[] current = {velocity.x, velocity.y, velocity.z};
        final double[] result = extra
            ? LegacyMath.extraKnockback(current, x / length, z / length, strength, s.extraHorizontal(), s.extraVertical())
            : LegacyMath.baseKnockback(current, x / length, z / length, strength / 0.4F, s.friction(), s.horizontal(), s.vertical(), s.verticalLimit());
        return new Vec3(result[0], result[1], result[2]);
    }
}
