package com.tyrianplugins.tyrian.antibot;

/**
 * The path of a player after a push of random strength: every tick has one right height.
 * A bot has to calculate Minecraft's gravity for this, repeating a recorded answer does not help.
 */
final class Arc {

    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.98;
    private static final double TOLERANCE = 0.02;
    private static final int LENGTH = 9;
    private static final int NEEDED = 4;

    private final double[] heights = new double[LENGTH];
    private double start = Double.NaN;
    private int tick;
    private int matched;

    Arc(final double push) {
        double speed = push;
        double height = 0;
        for (int i = 0; i < LENGTH; i++) {
            height += speed;
            this.heights[i] = height;
            speed = (speed - GRAVITY) * DRAG;
        }
    }

    /** @return true once enough positions were right, on the way up and on the way down */
    boolean move(final double from, final double to) {
        if (Double.isNaN(this.start)) {
            if (Math.abs(to - from - this.heights[0]) <= TOLERANCE) {
                this.start = from;
                this.tick = 1;
                this.matched = 1;
            }
            return false;
        }
        for (int i = this.tick; i < LENGTH; i++) { // tiny movements are not reported, so some ticks may be missing
            if (Math.abs(to - this.start - this.heights[i]) <= TOLERANCE && (to < from) == (this.heights[i] < this.heights[i - 1])) {
                this.tick = i + 1;
                this.matched++;
                return this.matched >= NEEDED && to < from;
            }
        }
        return false;
    }
}
