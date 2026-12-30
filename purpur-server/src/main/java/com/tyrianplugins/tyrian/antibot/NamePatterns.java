package com.tyrianplugins.tyrian.antibot;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Notices waves of names that only differ in their digits, such as Bot_1234 and Bot_1235. */
final class NamePatterns {

    private static final int MIN_LETTERS = 3;
    private static final int MAX_TRACKED = 10_000;

    private final long window;
    private final long blockTime;
    /** Pattern -> name -> when it was last seen. */
    private final Map<String, Map<String, Long>> recent = new HashMap<>();
    private final Map<String, Long> blockedUntil = new HashMap<>();

    enum Result {
        OK, BLOCKED, NEWLY_BLOCKED
    }

    NamePatterns(final long window, final long blockTime) {
        this.window = window;
        this.blockTime = blockTime;
    }

    /** The name without digits, or null if it has none or too little is left to compare. */
    static String pattern(final String name) {
        final String letters = name.toLowerCase(Locale.ROOT).replaceAll("[0-9]", "");
        return letters.length() == name.length() || letters.length() < MIN_LETTERS ? null : letters;
    }

    synchronized Result check(final String name, final int limit, final long now) {
        final String pattern = pattern(name);
        if (pattern == null || limit <= 0) {
            return Result.OK;
        }
        final Long until = this.blockedUntil.get(pattern);
        if (until != null) {
            if (until > now) {
                this.blockedUntil.put(pattern, now + this.blockTime); // still coming
                return Result.BLOCKED;
            }
            this.blockedUntil.remove(pattern);
        }
        if (this.recent.size() > MAX_TRACKED) {
            this.recent.clear();
        }
        final Map<String, Long> names = this.recent.computeIfAbsent(pattern, key -> new HashMap<>());
        names.values().removeIf(time -> time < now - this.window);
        names.put(name.toLowerCase(Locale.ROOT), now);
        if (names.size() < limit) {
            return Result.OK;
        }
        this.recent.remove(pattern);
        this.blockedUntil.put(pattern, now + this.blockTime);
        return Result.NEWLY_BLOCKED;
    }
}
