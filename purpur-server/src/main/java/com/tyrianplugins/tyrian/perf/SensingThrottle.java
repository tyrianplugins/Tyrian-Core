package com.tyrianplugins.tyrian.perf;

/** Called from Mob#serverAiStep. Clearing the sight cache less often saves ray traces for mobs that do nothing. */
public final class SensingThrottle {

    public static int interval = 1;

    private SensingThrottle() {
    }

    /** The entity id staggers mobs, so they do not all refresh in the same tick. */
    public static boolean shouldTick(final int tickCount, final int entityId, final boolean hasTarget) {
        return hasTarget || interval <= 1 || Math.floorMod(tickCount + entityId, interval) == 0;
    }
}
