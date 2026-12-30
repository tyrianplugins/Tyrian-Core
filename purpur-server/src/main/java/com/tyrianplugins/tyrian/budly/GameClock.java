package com.tyrianplugins.tyrian.budly;

/** Finds games that run too fast. After a connection problem many ticks arrive at once, so the player may catch up. */
final class GameClock {

    private static final double TICK = 50;
    private static final double ALLOWED = 350;
    /** After joining and after a failure. A late first packet would otherwise make everything after it look fast. */
    private static final int WARM_UP = 100;

    private long last;
    private double ahead;
    private int warmUp = WARM_UP;

    /** @return true if the player's game got too far ahead of real time */
    boolean tick(final long nanos) {
        if (this.last == 0) {
            this.last = nanos;
            return false;
        }
        this.ahead += TICK - (nanos - this.last) / 1_000_000.0;
        this.last = nanos;
        if (this.warmUp > 0) {
            this.warmUp--;
            this.ahead = Math.min(0, this.ahead);
            return false;
        }
        if (this.ahead > ALLOWED) {
            this.ahead = 0;
            this.warmUp = WARM_UP;
            return true;
        }
        return false;
    }

    void reset() {
        this.last = 0;
        this.ahead = 0;
        this.warmUp = WARM_UP;
    }
}
