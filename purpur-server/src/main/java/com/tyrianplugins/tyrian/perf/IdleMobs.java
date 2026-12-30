package com.tyrianplugins.tyrian.perf;

import com.tyrianplugins.tyrian.Tyrian;
import com.tyrianplugins.tyrian.TyrianConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/**
 * Called for every entity that Paper considers active, which for most mobs means within 32 blocks of a player.
 * Of those, mobs that have nothing to do tick less often, and even less from twice the distance on.
 */
public final class IdleMobs {

    private static int interval = 1;
    private static double distanceSquared;
    private static boolean onlyUnderLoad;

    private IdleMobs() {
    }

    public static void reload() {
        interval = TyrianConfig.bool("performance.idle-mobs.enabled") ? TyrianConfig.integer("performance.idle-mobs.tick-interval", 1, 10) : 1;
        final double distance = TyrianConfig.decimal("performance.idle-mobs.distance", 8, 512);
        distanceSquared = distance * distance;
        onlyUnderLoad = TyrianConfig.bool("performance.idle-mobs.only-under-load");
    }

    public static boolean shouldTick(final Entity entity) {
        if (interval <= 1 || !(entity instanceof final Mob mob) || Math.floorMod(entity.tickCount + entity.getId(), interval * 2) == 0
            || onlyUnderLoad && (Tyrian.governor() == null || Tyrian.governor().level() == 0)) {
            return true;
        }
        // Never freeze anything in the air, in a fight, in water, being ridden or on a lead.
        if (!mob.onGround() || mob.getTarget() != null || mob.hurtTime > 0 || mob.isInWater() || mob.isPassenger() || mob.isVehicle() || mob.isLeashed()) {
            return true;
        }
        double nearest = Double.MAX_VALUE;
        for (final Player player : entity.level().players()) {
            nearest = Math.min(nearest, player.distanceToSqr(entity));
        }
        // Not this mob's turn if it is far away; at middle distance it still gets every interval-th tick.
        return nearest < distanceSquared || nearest < distanceSquared * 4 && Math.floorMod(entity.tickCount + entity.getId(), interval) == 0;
    }
}
