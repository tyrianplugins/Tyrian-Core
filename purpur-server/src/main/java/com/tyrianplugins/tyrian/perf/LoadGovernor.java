package com.tyrianplugins.tyrian.perf;

import com.mojang.logging.LogUtils;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import com.tyrianplugins.tyrian.TyrianConfig;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.SpawnCategory;
import org.slf4j.Logger;

/** Trades simulation distance and mob caps for tick time while the server is overloaded. */
public final class LoadGovernor implements Runnable {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final int SAMPLES_TO_RAISE = 2;
    private static final int SAMPLES_TO_RECOVER = 6;

    /** What a world looked like before we touched it, and what we set, so manual changes are never overwritten. */
    private static final class Baseline {
        int view;
        int appliedView;
        int simulation;
        int appliedSimulation;
        final Map<SpawnCategory, Integer> caps = new EnumMap<>(SpawnCategory.class);
        final Map<SpawnCategory, Integer> appliedCaps = new EnumMap<>(SpawnCategory.class);
    }

    private final Map<UUID, Baseline> baselines = new HashMap<>();
    private int level;
    private boolean lowMemory;
    private int high;
    private int low;

    public int level() {
        return this.level;
    }

    @Override
    public void run() {
        if (!TyrianConfig.bool("performance.load-governor.enabled")) {
            if (this.level > 0) {
                this.restoreAll();
            }
            return;
        }
        final double mspt = Bukkit.getAverageTickTime();
        final double raise = TyrianConfig.decimal("performance.load-governor.raise-above-mspt", 5, 1000);
        final int memoryLimit = TyrianConfig.integer("performance.load-governor.raise-above-memory-percent", 0, 100);
        final int memory = Memory.livePercent();
        final boolean full = memoryLimit > 0 && memory >= memoryLimit;
        this.lowMemory |= full;
        final int next = this.nextLevel(full ? Math.max(mspt, raise + 1) : mspt, raise,
            TyrianConfig.decimal("performance.load-governor.recover-below-mspt", 1, 1000),
            TyrianConfig.integer("performance.load-governor.max-level", 1, 10));
        if (next != this.level) {
            LOGGER.info("Load level {} -> {} ({} ms per tick, {}% memory)", this.level, next, String.format(Locale.ROOT, "%.1f", mspt), memory);
            this.level = next;
            this.apply();
        }
    }

    /** Needs several samples in a row, so a single lag spike does not change anything. */
    int nextLevel(final double mspt, final double raiseAbove, final double recoverBelow, final int max) {
        this.high = mspt > raiseAbove ? this.high + 1 : 0;
        this.low = mspt < Math.min(recoverBelow, raiseAbove) ? this.low + 1 : 0;
        if (this.high >= SAMPLES_TO_RAISE && this.level < max) {
            this.high = 0;
            return this.level + 1;
        }
        if (this.low >= SAMPLES_TO_RECOVER && this.level > 0) {
            this.low = 0;
            return this.level - 1;
        }
        return Math.min(this.level, max);
    }

    private void apply() {
        if (this.level == 0) {
            this.restoreAll();
            return;
        }
        final int minimum = TyrianConfig.integer("performance.load-governor.min-simulation-distance", 2, 32);
        final double factor = Math.max(0, 1 - this.level * TyrianConfig.decimal("performance.load-governor.mob-cap-reduction", 0, 1));
        final List<String> ignored = TyrianConfig.names("performance.load-governor.ignored-worlds");
        for (final World world : Bukkit.getWorlds()) {
            if (ignored.contains(world.getName().toLowerCase(Locale.ROOT))) {
                continue;
            }
            final Baseline base = this.baselines.computeIfAbsent(world.getUID(), id -> capture(world));
            if (world.getSimulationDistance() == base.appliedSimulation) {
                base.appliedSimulation = Math.min(base.simulation, Math.max(minimum, base.simulation - this.level));
                world.setSimulationDistance(base.appliedSimulation);
            }
            if (this.lowMemory && world.getViewDistance() == base.appliedView) { // loaded chunks are what fills the memory
                final int smallest = TyrianConfig.integer("performance.load-governor.min-view-distance", 2, 32);
                base.appliedView = Math.min(base.view, Math.max(smallest, base.view - this.level * 2));
                world.setViewDistance(base.appliedView);
            }
            base.caps.forEach((category, cap) -> {
                if (world.getSpawnLimit(category) == base.appliedCaps.get(category)) {
                    final int reduced = (int) Math.floor(cap * factor);
                    world.setSpawnLimit(category, reduced);
                    base.appliedCaps.put(category, reduced);
                }
            });
        }
    }

    private static Baseline capture(final World world) {
        final Baseline base = new Baseline();
        base.view = world.getViewDistance();
        base.appliedView = base.view;
        base.simulation = world.getSimulationDistance();
        base.appliedSimulation = base.simulation;
        for (final SpawnCategory category : SpawnCategory.values()) {
            if (category != SpawnCategory.MISC) {
                final int cap = world.getSpawnLimit(category);
                base.caps.put(category, cap);
                base.appliedCaps.put(category, cap);
            }
        }
        return base;
    }

    public void restoreAll() {
        this.baselines.forEach((id, base) -> {
            final World world = Bukkit.getWorld(id);
            if (world == null) {
                return;
            }
            if (base.view != base.appliedView && world.getViewDistance() == base.appliedView) {
                world.setViewDistance(base.view);
            }
            if (world.getSimulationDistance() == base.appliedSimulation) {
                world.setSimulationDistance(base.simulation);
            }
            base.caps.forEach((category, cap) -> {
                if (world.getSpawnLimit(category) == base.appliedCaps.get(category)) {
                    world.setSpawnLimit(category, cap);
                }
            });
        });
        this.baselines.clear();
        this.level = 0;
        this.lowMemory = false;
        this.high = 0;
        this.low = 0;
    }

    /** Start over with the new settings. */
    public void reload() {
        this.restoreAll();
    }
}
