package com.tyrianplugins.tyrian.grief;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.slf4j.Logger;

/** Who changed which block. Recent changes stay in memory for rollbacks and are also written to one file per day. */
public final class BlockLog {

    public record Position(String world, int x, int y, int z) {
        static Position of(final Block block) {
            return new Position(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        }
    }

    public record Change(long time, String player, Position position, String before, String after, boolean placed) {

        String line() {
            return String.join("\t", String.valueOf(this.time), this.player, this.position.world, String.valueOf(this.position.x), String.valueOf(this.position.y),
                String.valueOf(this.position.z), this.before, this.after, this.placed ? "+" : "-");
        }

        static Change parse(final String line) {
            final String[] p = line.split("\t");
            return p.length != 9 ? null : new Change(Long.parseLong(p[0]), p[1], new Position(p[2], Integer.parseInt(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5])), p[6], p[7], p[8].equals("+"));
        }
    }

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path FOLDER = Path.of("tyrian-blocklog");
    private static final int PER_TICK = 500;
    private static boolean enabled;
    private static int capacity;
    private static int keepDays;

    /** Oldest first. Main thread only. */
    private final Deque<Change> changes = new ArrayDeque<>();
    /** Who placed a block that is still standing. */
    private final Map<Position, String> owners = new HashMap<>();
    private final List<String> unwritten = new ArrayList<>();
    private boolean rollingBack;
    /** The same few hundred texts repeat all the time. Keeping each one once saves more than half of the memory. */
    private final Map<String, String> texts = new HashMap<>();

    public static void reload() {
        enabled = TyrianConfig.bool("anti-grief.block-log.enabled");
        capacity = TyrianConfig.integer("anti-grief.block-log.max-changes", 1000, 5_000_000);
        keepDays = TyrianConfig.integer("anti-grief.block-log.keep-days", 1, 365);
    }

    public static boolean enabled() {
        return enabled;
    }

    public void add(final String player, final Block block, final BlockData before, final BlockData after, final boolean placed) {
        if (!enabled || this.rollingBack) {
            return;
        }
        final Change change = new Change(System.currentTimeMillis(), player, Position.of(block), before.getAsString(), after.getAsString(), placed);
        this.remember(change);
        this.unwritten.add(change.line());
    }

    private String shared(final String text) {
        if (this.texts.size() > 50_000) {
            this.texts.clear();
        }
        final String known = this.texts.putIfAbsent(text, text);
        return known == null ? text : known;
    }

    private void remember(final Change raw) {
        final Change change = new Change(raw.time, this.shared(raw.player), new Position(this.shared(raw.position.world), raw.position.x, raw.position.y, raw.position.z),
            this.shared(raw.before), this.shared(raw.after), raw.placed);
        this.changes.addLast(change);
        if (change.placed) {
            this.owners.put(change.position, change.player);
        } else {
            this.owners.remove(change.position);
        }
        while (this.changes.size() > capacity) {
            final Change old = this.changes.removeFirst();
            if (old.placed) {
                this.owners.remove(old.position, old.player);
            }
        }
    }

    public String ownerOf(final Block block) {
        return this.owners.get(Position.of(block));
    }

    // ---- rollback ----

    public List<Change> find(final String player, final long since) {
        final List<Change> found = new ArrayList<>();
        for (final Iterator<Change> it = this.changes.descendingIterator(); it.hasNext(); ) {
            final Change change = it.next();
            if (change.time < since) {
                break;
            }
            if (change.player.equalsIgnoreCase(player)) {
                found.add(change);
            }
        }
        return found;
    }

    /** Newest first, a few hundred blocks per tick. Blocks that somebody else changed afterwards are left alone. */
    public void rollback(final List<Change> found, final BiConsumer<Integer, Integer> done) {
        this.step(new ArrayDeque<>(found), new HashSet<>(found), 0, 0, done);
    }

    private void step(final Deque<Change> todo, final Set<Change> all, final int restoredBefore, final int skippedBefore, final BiConsumer<Integer, Integer> done) {
        int restored = restoredBefore;
        int skipped = skippedBefore;
        this.rollingBack = true;
        try {
            for (int i = 0; i < PER_TICK && !todo.isEmpty(); i++) {
                final Change change = todo.poll();
                final World world = Bukkit.getWorld(change.position.world);
                if (world == null) {
                    skipped++;
                    continue;
                }
                final Block block = world.getBlockAt(change.position.x, change.position.y, change.position.z);
                final Material expected = Bukkit.createBlockData(change.after).getMaterial();
                if (block.getType() != expected && !(expected.isAir() && (block.getType().isAir() || block.isLiquid() || block.getType() == Material.FIRE))) {
                    skipped++;
                    continue;
                }
                block.setBlockData(Bukkit.createBlockData(change.before), false);
                if (change.placed) {
                    this.owners.remove(change.position);
                }
                restored++;
            }
        } finally {
            this.rollingBack = false;
        }
        final int totalRestored = restored;
        final int totalSkipped = skipped;
        if (todo.isEmpty()) {
            this.changes.removeIf(all::contains);
            done.accept(totalRestored, totalSkipped);
        } else {
            Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> this.step(todo, all, totalRestored, totalSkipped, done));
        }
    }

    // ---- files ----

    /** Every few seconds, and when the server stops. */
    public void flush(final boolean now) {
        if (this.unwritten.isEmpty()) {
            return;
        }
        final List<String> lines = List.copyOf(this.unwritten);
        this.unwritten.clear();
        final Path file = FOLDER.resolve(LocalDate.now() + ".tsv");
        final Runnable write = () -> {
            synchronized (BlockLog.class) {
                try {
                    Files.createDirectories(FOLDER);
                    Files.write(file, lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (final IOException ex) {
                    LOGGER.error("Could not write {}", file, ex);
                }
            }
        };
        if (now) {
            write.run();
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(TyrianPlugin.INSTANCE, write);
        }
    }

    /** Reads the newest files until the memory limit is reached and deletes the ones that are too old. */
    public void loadFiles() {
        if (!enabled || !Files.isDirectory(FOLDER)) {
            return;
        }
        final List<Path> days = new ArrayList<>();
        try (Stream<Path> files = Files.list(FOLDER)) {
            for (final Path file : files.sorted().toList()) {
                final String name = file.getFileName().toString();
                try {
                    if (!name.endsWith(".tsv")) {
                        continue;
                    }
                    if (LocalDate.parse(name.substring(0, name.length() - 4)).isBefore(LocalDate.now().minusDays(keepDays))) {
                        Files.delete(file);
                    } else {
                        days.add(file);
                    }
                } catch (final DateTimeParseException ignored) {
                    // not one of ours
                }
            }
            final Deque<List<String>> newest = new ArrayDeque<>();
            int total = 0;
            for (int i = days.size() - 1; i >= 0 && total < capacity; i--) {
                final List<String> lines = Files.readAllLines(days.get(i));
                newest.addFirst(lines);
                total += lines.size();
            }
            for (final List<String> lines : newest) {
                for (final String line : lines) {
                    try {
                        final Change change = Change.parse(line);
                        if (change != null) {
                            this.remember(change);
                        }
                    } catch (final NumberFormatException ignored) {
                        // half-written last line after a crash
                    }
                }
            }
        } catch (final IOException ex) {
            LOGGER.error("Could not read the block log", ex);
        }
    }
}
