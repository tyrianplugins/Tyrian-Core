package com.tyrianplugins.tyrian.budly;

import java.util.ArrayDeque;
import java.util.Deque;

/** Collects how a player aims at one opponent and lets the network judge it. Must match features() and fighting() in train.py. */
final class Duel {

    private static final int GROUP = 8;
    private static final long FORGET = 10 * 60_000L;

    private record Score(long time, double value) {
    }

    private final Brain brain;
    private final float[][] ticks = new float[5][Brain.TICKS + 1];
    private int count;
    private final Deque<Score> scores = new ArrayDeque<>();
    private double latest = Double.NaN;

    Duel(final Brain brain) {
        this.brain = brain;
    }

    /** The opponent changed or something was skipped. What was judged before stays. */
    void interrupt() {
        this.count = 0;
    }

    /**
     * One tick: the view, and the opponent relative to the feet of the player.
     *
     * @return true when a new judgement is ready
     */
    boolean tick(final float yaw, final float pitch, final double x, final double y, final double z, final long now) {
        final double flat = Math.hypot(x, z);
        final double height = y + 0.9 - 1.62;
        this.ticks[0][this.count] = yaw;
        this.ticks[1][this.count] = pitch;
        this.ticks[2][this.count] = (float) Math.toDegrees(Math.atan2(-x, z));
        this.ticks[3][this.count] = (float) -Math.toDegrees(Math.atan2(height, flat));
        this.ticks[4][this.count] = (float) Math.sqrt(flat * flat + height * height);
        if (++this.count <= Brain.TICKS) {
            return false;
        }
        final float[][] window = window(this.ticks);
        for (final float[] row : this.ticks) {
            row[0] = row[Brain.TICKS]; // the last tick is the start of the next window
        }
        this.count = 1;
        if (window == null) {
            return false;
        }
        this.scores.removeIf(score -> now - score.time > FORGET);
        this.scores.addLast(new Score(now, Math.clamp(this.brain.judge(window), -8, 8)));
        if (this.scores.size() > GROUP) {
            this.scores.removeFirst();
        }
        this.latest = this.scores.stream().mapToDouble(Score::value).average().orElse(0);
        return this.scores.size() == GROUP;
    }

    /** Average over the last fights, NaN if nothing was judged yet. */
    double score() {
        return this.latest;
    }

    int judged() {
        return this.scores.size();
    }

    void restart() {
        this.scores.clear();
    }

    /** Null if this was no fight: too far away, not looking at the opponent, or hardly any turning. */
    static float[][] window(final float[][] ticks) {
        final int n = Brain.TICKS;
        final float[][] result = new float[Brain.CHANNELS][n];
        double error = 0;
        double moved = 0;
        double distance = 0;
        for (int i = 0; i < n; i++) {
            final float turn = wrap(ticks[0][i + 1] - ticks[0][i]);
            final float off = wrap(ticks[2][i + 1] - ticks[0][i + 1]);
            error += Math.abs(off) / n;
            distance += ticks[4][i + 1] / n;
            if (i > 0) {
                moved += Math.abs(turn);
            }
            result[0][i] = asinh(turn / 2);
            result[1][i] = asinh((ticks[1][i + 1] - ticks[1][i]) / 2);
            result[2][i] = asinh(off / 5);
            result[3][i] = asinh((ticks[3][i + 1] - ticks[1][i + 1]) / 5);
            result[4][i] = asinh(wrap(ticks[2][i + 1] - ticks[2][i]) / 2);
            result[5][i] = asinh((ticks[3][i + 1] - ticks[3][i]) / 2);
            result[6][i] = ticks[4][i + 1] / 4;
        }
        return error < 45 && moved > 15 && distance < 6 && distance > 0.5 ? result : null;
    }

    private static float wrap(final float degrees) {
        return (float) (degrees - 360 * Math.floor((degrees + 180) / 360));
    }

    private static float asinh(final double value) {
        final double size = Math.abs(value);
        return (float) Math.copySign(Math.log(size + Math.sqrt(size * size + 1)), value);
    }
}
