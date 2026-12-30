package com.tyrianplugins.tyrian.perf;

import com.mojang.logging.LogUtils;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;

/** What the server really needs, as opposed to garbage that Java has not cleaned up yet. */
public final class Memory {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final long MB = 1024 * 1024;

    private Memory() {
    }

    /** Percent of the maximum that was still in use right after the last garbage collections. 0 while unknown. */
    public static int livePercent() {
        return (int) (live() * 100 / Runtime.getRuntime().maxMemory());
    }

    private static long live() {
        long used = 0;
        for (final MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            final MemoryUsage after = pool.getType() == MemoryType.HEAP ? pool.getCollectionUsage() : null;
            used += after == null ? 0 : after.getUsed();
        }
        return used;
    }

    public static List<String> report() {
        final Runtime runtime = Runtime.getRuntime();
        final List<String> lines = new ArrayList<>();
        lines.add("Used now: " + (runtime.totalMemory() - runtime.freeMemory()) / MB + " MB of " + runtime.maxMemory() / MB + " MB (includes garbage)");
        lines.add("After last clean-up: " + (live() == 0 ? "not known yet" : live() / MB + " MB (" + livePercent() + "%)"));
        for (final GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (collector.getCollectionCount() > 0) {
                lines.add(collector.getName() + ": " + collector.getCollectionCount() + " runs, " + collector.getCollectionTime() / collector.getCollectionCount() + " ms on average");
            }
        }
        lines.addAll(advice());
        return lines;
    }

    /** Start options that are worth changing. */
    static List<String> advice() {
        final List<String> advice = new ArrayList<>();
        final long max = Runtime.getRuntime().maxMemory() / MB;
        final List<String> options = ManagementFactory.getRuntimeMXBean().getInputArguments();
        final boolean heapSet = options.stream().anyMatch(option -> option.startsWith("-Xmx") || option.startsWith("-XX:MaxRAMPercentage"));
        if (ManagementFactory.getOperatingSystemMXBean() instanceof final com.sun.management.OperatingSystemMXBean system) {
            final long machine = system.getTotalMemorySize() / MB;
            if (max > machine * 85 / 100) {
                advice.add("Java may use " + max + " MB, but the machine has " + machine + " MB. Lower -Xmx, or the system can kill the server");
            }
        }
        if (!heapSet) {
            advice.add("No -Xmx is set. Use scripts/start.sh from the Tyrian repository, or set it yourself");
        } else if (max < 1900) {
            advice.add("Less than 2 GB can cause constant garbage collection");
        }
        if (ManagementFactory.getGarbageCollectorMXBeans().stream().anyMatch(collector -> collector.getName().equals("Copy") || collector.getName().startsWith("PS "))) {
            advice.add("This garbage collector stops the server for long moments. Add -XX:+UseG1GC");
        }
        if (Runtime.version().feature() >= 25 && !options.contains("-XX:+UseCompactObjectHeaders")) {
            advice.add("Java 25 can use less memory with -XX:+UseCompactObjectHeaders");
        }
        return advice;
    }

    public static void logAdvice() {
        advice().forEach(line -> LOGGER.warn("[Memory] {}", line));
    }
}
