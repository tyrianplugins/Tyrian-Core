package com.tyrianplugins.tyrian.budly;

/** Compares each tick of movement with gravity and with the fastest legal walking. Knows nothing of the server, so it can be tested. */
final class Motion {

    enum Result {
        FINE, FLY, HIGH_JUMP, SPEED, NO_FALL
    }

    /** What is around the player. */
    record Surroundings(boolean air, boolean special, boolean lowCeiling) {
    }

    /** What the player's abilities allow right now. */
    record Limits(double gravity, double jump, double step, double walkSpeed, int pingTicks) {
    }

    private static final double DRAG = 0.98;
    private static final double TOLERANCE = 0.025;
    private static final int WINDOW = 20;

    private final double[] distances = new double[WINDOW];
    private int moves;
    private double lastDy = Double.NaN;
    private int airTicks;
    private double hover;
    private int groundInAir;
    private int grace;
    private double fastest;
    private int fastestAge;

    /** Something happened that this class does not simulate, such as a teleport or water. */
    void pause(final int ticks) {
        this.grace = Math.max(this.grace, ticks);
        this.lastDy = Double.NaN;
        this.airTicks = 0;
        this.hover = 0;
        this.groundInAir = 0;
        this.moves = 0;
    }

    boolean paused() {
        return this.grace > 0;
    }

    Result tick(final double horizontal, final double dy, final boolean claimsGround, final Surroundings around, final Limits limits) {
        if (around.special) {
            this.pause(20);
        }
        if (this.grace > 0) {
            this.grace--;
            return Result.FINE;
        }
        Result result = Result.FINE;

        // ---- up and down ----
        if (this.airTicks == 0 && !Double.isNaN(this.lastDy) && dy > Math.max(limits.jump, limits.step) + 0.05) {
            result = Result.HIGH_JUMP;
        }
        if (around.air) {
            this.airTicks++;
            if (this.airTicks >= 3 && !Double.isNaN(this.lastDy)) {
                final double expected = (this.lastDy - limits.gravity) * DRAG;
                this.hover = dy > expected + TOLERANCE ? this.hover + 1 : Math.max(0, this.hover - 0.5);
                if (this.hover >= 6) {
                    this.hover = 2;
                    result = Result.FLY;
                }
            }
            if (claimsGround) {
                // Somebody else may have just removed the block below, which this player's game learns later.
                this.groundInAir += this.airTicks > 2 && dy < -0.5 ? 10 : 1;
                if (this.groundInAir > 12 + limits.pingTicks) {
                    this.groundInAir = 0;
                    result = Result.NO_FALL;
                }
            } else if (this.groundInAir > 0) {
                this.groundInAir--;
            }
        } else {
            this.airTicks = 0;
            this.hover = 0;
            this.groundInAir = 0;
        }
        this.lastDy = dy;

        // ---- sideways ----
        if (limits.walkSpeed >= this.fastest || ++this.fastestAge > 2 * WINDOW) {
            this.fastest = limits.walkSpeed;
            this.fastestAge = 0;
        }
        this.distances[this.moves++ % WINDOW] = horizontal;
        if (this.moves >= WINDOW) {
            double sum = 0;
            for (final double distance : this.distances) {
                sum += distance;
            }
            // Sprinting and jumping reaches 0.36 blocks per tick, a low ceiling makes it faster.
            final double limit = 0.40 + Math.max(0, this.fastest - 0.13) * 3 + (around.lowCeiling ? 0.17 : 0);
            if (sum / WINDOW > limit) {
                this.moves = 0;
                result = Result.SPEED;
            }
        }
        return result;
    }
}
