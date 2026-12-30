package com.tyrianplugins.tyrian.perf;

import com.tyrianplugins.tyrian.Tyrian;
import com.tyrianplugins.tyrian.TyrianConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/** Called for every active entity. Mobs that nobody is close to and that have nothing to do tick less often. */
public final class DistantMobs {

    private static int interval = 1;
    private static double distanceSquared;
    private static boolean onlyUnderLoad;

    private DistantMobs() {
    }

    public static void reload() {
        interval = TyrianConfig.bool("performance.distant-mobs.enabled") ? TyrianConfig.integer("performance.distant-mobs.tick-interval", 1, 10) : 1;
        final double distance = TyrianConfig.decimal("performance.distant-mobs.distance", 8, 512);
        distanceSquared = distance * distance;
        onlyUnderLoad = TyrianConfig.bool("performance.distant-mobs.only-under-load");
    }

    public static boolean shouldTick(final Entity entity) {
        if (interval <= 1 || !(entity instanceof final Mob mob) || (entity.tickCount + entity.getId()) % interval == 0
            || onlyUnderLoad && (Tyrian.governor() == null || Tyrian.governor().level() == 0)) {
            return true;
        }
        // Never freeze anything in the air, in a fight, in water, being ridden or on a lead.
        if (!mob.onGround() || mob.getTarget() != null || mob.hurtTime > 0 || mob.isInWater() || mob.isPassenger() || mob.isVehicle() || mob.isLeashed()) {
            return true;
        }
        for (final Player player : entity.level().players()) {
            if (player.distanceToSqr(entity) < distanceSquared) {
                return true;
            }
        }
        return false;
    }
}
