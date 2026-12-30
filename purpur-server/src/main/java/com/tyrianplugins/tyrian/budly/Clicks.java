package com.tyrianplugins.tyrian.budly;

import java.util.Arrays;

/**
 * Finds programs that click for the player. Counts in ticks of the player's own game, so a bad connection changes nothing.
 * Humans drift: the longer they click, the further they get from a steady beat. Simple programs keep the beat.
 */
final class Clicks {

    enum Result {
        FINE, TOO_FAST, TOO_REGULAR
    }

    static final int SAMPLE = 100;
    private static final int PAUSE = 10;
    private static final int RATE_TICKS = 40;
    private static final double SLOWEST = 6;
    /** Rounding a perfectly even beat to whole ticks already gives 0.29. */
    private static final double STEADY = 0.36;

    private final int[] times = new int[SAMPLE];
    private final int[] recent = new int[RATE_TICKS];
    private int count;
    private int now;
    private int last;
    private int steadySamples;
    private double rate;
    private double highest;
    private double drift = -1;

    /** One tick of the player's game with this many clicks. */
    Result tick(final int clicks, final double maxPerSecond) {
        this.now++;
        this.recent[this.now % RATE_TICKS] = clicks;
        this.rate = Arrays.stream(this.recent).sum() * 20.0 / RATE_TICKS;
        this.highest = Math.max(this.highest, this.rate);
        if (clicks == 0) {
            return Result.FINE;
        }
        if (this.now - this.last > PAUSE) {
            this.count = 0;
            this.steadySamples = 0;
        }
        this.last = this.now;
        if (this.rate > maxPerSecond) {
            Arrays.fill(this.recent, 0);
            return Result.TOO_FAST;
        }
        for (int i = 0; i < clicks && this.count < SAMPLE; i++) {
            this.times[this.count++] = this.now;
        }
        if (this.count < SAMPLE) {
            return Result.FINE;
        }
        this.count = 0;
        this.drift = drift(this.times);
        final double seconds = (this.times[SAMPLE - 1] - this.times[0]) / 20.0;
        this.steadySamples = this.drift < STEADY && SAMPLE / seconds >= SLOWEST ? this.steadySamples + 1 : 0;
        return this.steadySamples >= 2 ? Result.TOO_REGULAR : Result.FINE;
    }

    /** How far the clicks are from the best fitting even beat, in ticks (standard deviation). */
    static double drift(final int[] times) {
        final int n = times.length;
        double meanTime = 0;
        for (final int time : times) {
            meanTime += (double) time / n;
        }
        final double meanIndex = (n - 1) / 2.0;
        double both = 0;
        double index = 0;
        for (int i = 0; i < n; i++) {
            both += (i - meanIndex) * (times[i] - meanTime);
            index += (i - meanIndex) * (i - meanIndex);
        }
        final double beat = both / index;
        double error = 0;
        for (int i = 0; i < n; i++) {
            final double off = times[i] - meanTime - beat * (i - meanIndex);
            error += off * off;
        }
        return Math.sqrt(error / n);
    }

    double rate() {
        return this.rate;
    }

    double highest() {
        return this.highest;
    }

    /** -1 until there was a long enough series. */
    double lastDrift() {
        return this.drift;
    }
}
