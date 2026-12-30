package com.tyrianplugins.tyrian.perf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * /tyrian optimize: faster values for the settings of Minecraft, Spigot and Paper.
 * Only values that are still the default are changed, so nobody's own choices are lost. Every run keeps a backup.
 */
public final class Optimizer {

    public record Change(Path file, String key, String from, String to, String effect) {
    }

    private static final Path PROPERTIES = Path.of("server.properties");
    private static final Path BUKKIT = Path.of("bukkit.yml");
    private static final Path SPIGOT = Path.of("spigot.yml");
    private static final Path PAPER = Path.of("config", "paper-world-defaults.yml");
    private static final Path BACKUPS = Path.of("tyrian-config-backup");
    private static final String WORLD = "world-settings.default.";

    static final List<Change> ALL = List.of(
        new Change(PROPERTIES, "view-distance", "10", "8", "RAM, FPS: a third fewer chunks per player"),
        new Change(PROPERTIES, "simulation-distance", "10", "6", "CPU: farms and mobs stop 6 chunks away from players"),
        new Change(BUKKIT, "spawn-limits.monsters", "70", "50", "CPU: fewer monsters"),
        new Change(SPIGOT, WORLD + "entity-activation-range.animals", "32", "20", "CPU: distant animals rest"),
        new Change(SPIGOT, WORLD + "entity-activation-range.monsters", "32", "24", "CPU: distant monsters rest"),
        new Change(SPIGOT, WORLD + "entity-activation-range.villagers", "32", "20", "CPU: distant villagers rest"),
        new Change(SPIGOT, WORLD + "entity-tracking-range.animals", "96", "64", "FPS, network: animals visible up to 64 blocks"),
        new Change(SPIGOT, WORLD + "entity-tracking-range.monsters", "96", "64", "FPS, network: monsters visible up to 64 blocks"),
        new Change(SPIGOT, WORLD + "entity-tracking-range.misc", "96", "48", "FPS, network: item frames and items up to 48 blocks"),
        new Change(SPIGOT, WORLD + "merge-radius.item", "0.5", "2.5", "FPS, CPU: dropped items stack together"),
        new Change(PAPER, "chunks.max-auto-save-chunks-per-tick", "24", "8", "CPU: smoother saving"),
        new Change(PAPER, "chunks.prevent-moving-into-unloaded-chunks", "false", "true", "CPU: no lag from fast flying"),
        new Change(PAPER, "collisions.max-entity-collisions", "8", "2", "CPU: crowded mob farms"),
        new Change(PAPER, "environment.optimize-explosions", "false", "true", "CPU: large TNT explosions"),
        new Change(PAPER, "hopper.ignore-occluding-blocks", "false", "true", "CPU: hoppers below full blocks"),
        new Change(PAPER, "misc.redstone-implementation", "VANILLA", "ALTERNATE_CURRENT", "CPU: much faster redstone wire"),
        new Change(PAPER, "misc.update-pathfinding-on-block-update", "true", "false", "CPU: mobs near redstone and farms"),
        new Change(PAPER, "tick-rates.mob-spawner", "1", "2", "CPU: spawners check every second tick")
    );

    private Optimizer() {
    }

    /** Changes whose setting still has its default value. */
    public static List<Change> pending() throws IOException {
        final List<Change> pending = new ArrayList<>();
        for (final Map.Entry<Path, List<Change>> entry : byFile().entrySet()) {
            if (!Files.exists(entry.getKey())) {
                continue;
            }
            final Map<String, String> values = read(entry.getKey(), entry.getValue());
            entry.getValue().stream().filter(change -> change.from.equalsIgnoreCase(values.get(change.key))).forEach(pending::add);
        }
        return pending;
    }

    /** Writes the changes and returns the folder with the old files. They apply on the next start. */
    public static Path apply(final List<Change> changes) throws IOException {
        final Path backup = Files.createDirectories(BACKUPS.resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"))));
        final Map<Path, List<Change>> files = new LinkedHashMap<>();
        changes.forEach(change -> files.computeIfAbsent(change.file, file -> new ArrayList<>()).add(change));
        for (final Path file : files.keySet()) {
            Files.copy(file, backup.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
        for (final Map.Entry<Path, List<Change>> entry : files.entrySet()) {
            final String updated = entry.getKey().equals(PROPERTIES) ? properties(entry.getKey(), entry.getValue()) : yaml(entry.getKey(), entry.getValue());
            Files.writeString(entry.getKey(), updated, StandardCharsets.UTF_8);
        }
        return backup;
    }

    /** Puts the newest backup back. Returns null if there is none. */
    public static Path undo() throws IOException {
        if (!Files.isDirectory(BACKUPS)) {
            return null;
        }
        final Path newest;
        try (Stream<Path> folders = Files.list(BACKUPS)) {
            newest = folders.filter(Files::isDirectory).filter(folder -> !folder.toString().endsWith("_undone")).max(Path::compareTo).orElse(null);
        }
        if (newest == null) {
            return null;
        }
        for (final Path file : List.of(PROPERTIES, BUKKIT, SPIGOT, PAPER)) {
            final Path old = newest.resolve(file.getFileName());
            if (Files.exists(old)) {
                Files.copy(old, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return Files.move(newest, newest.resolveSibling(newest.getFileName() + "_undone"));
    }

    private static Map<Path, List<Change>> byFile() {
        final Map<Path, List<Change>> files = new LinkedHashMap<>();
        ALL.forEach(change -> files.computeIfAbsent(change.file, file -> new ArrayList<>()).add(change));
        return files;
    }

    private static Map<String, String> read(final Path file, final List<Change> wanted) throws IOException {
        final Map<String, String> values = new LinkedHashMap<>();
        if (file.equals(PROPERTIES)) {
            for (final String line : Files.readAllLines(file)) {
                final int split = line.indexOf('=');
                if (split > 0 && !line.startsWith("#")) {
                    values.put(line.substring(0, split).trim(), line.substring(split + 1).trim());
                }
            }
        } else {
            final YamlConfiguration yaml = load(file);
            wanted.forEach(change -> values.put(change.key, String.valueOf(yaml.get(change.key))));
        }
        return values;
    }

    private static String properties(final Path file, final List<Change> changes) throws IOException {
        final List<String> lines = new ArrayList<>(Files.readAllLines(file));
        for (final Change change : changes) {
            lines.replaceAll(line -> line.startsWith(change.key + "=") ? change.key + "=" + change.to : line);
        }
        return String.join("\n", lines) + "\n";
    }

    private static String yaml(final Path file, final List<Change> changes) throws IOException {
        final YamlConfiguration yaml = load(file);
        for (final Change change : changes) {
            final Object old = yaml.get(change.key);
            yaml.set(change.key, switch (old) {
                case final Boolean flag -> Boolean.parseBoolean(change.to);
                case final Integer number -> Integer.parseInt(change.to);
                case final Double number -> Double.parseDouble(change.to);
                case null, default -> change.to;
            });
        }
        return yaml.saveToString();
    }

    private static YamlConfiguration load(final Path file) throws IOException {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().parseComments(true);
        try {
            yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
        } catch (final InvalidConfigurationException ex) {
            throw new IOException(file + " has a syntax error", ex);
        }
        return yaml;
    }
}
