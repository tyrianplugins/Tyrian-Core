package com.tyrianplugins.tyrian.staff;

import java.util.ArrayDeque;
import java.util.Deque;

/** One player's amount of one kind of valuables, and how much of it came from nowhere. Plain numbers, so it can be tested. */
final class Balance {

    private record Gain(long time, int amount) {
    }

    private final Deque<Gain> gains = new ArrayDeque<>();
    private int own;
    private int container;
    private int explained;

    /** Start over, for example after joining or changing the world. */
    void reset(final int own, final int container) {
        this.own = own;
        this.container = container;
        this.explained = 0;
        this.gains.clear();
    }

    /** Picked up from the ground. */
    void explain(final int amount) {
        this.explained += amount;
    }

    /** A different container is open now, or none (0). */
    void container(final int amount) {
        this.container = amount;
    }

    /**
     * @param ownNow       what the player carries, including the ender chest
     * @param containerNow what is in the open container, 0 if none
     * @return how much appeared without a source within the window
     */
    int update(final int ownNow, final int containerNow, final long now, final long window) {
        final int taken = this.container - containerNow;
        final int unexplained = ownNow - this.own - taken - this.explained;
        this.own = ownNow;
        this.container = containerNow;
        this.explained = 0;
        if (unexplained != 0) {
            this.gains.addLast(new Gain(now, unexplained)); // losses count too: dropping and getting back is no gain
        }
        while (!this.gains.isEmpty() && this.gains.peekFirst().time < now - window) {
            this.gains.removeFirst();
        }
        int sum = 0;
        for (final Gain gain : this.gains) {
            sum = Math.max(0, sum + gain.amount);
        }
        return sum;
    }

    void forgive() {
        this.gains.clear();
    }
}
