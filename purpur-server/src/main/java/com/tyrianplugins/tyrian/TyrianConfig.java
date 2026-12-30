package com.tyrianplugins.tyrian;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.slf4j.Logger;

/**
 * Loads tyrian.yml. The bundled default file is the single source of truth: missing keys (and their
 * comments) are copied from it, so an update never leaves a user with an incomplete config.
 * <p>
 * This is first used before the server exists (plugin scanner), so it must not touch {@code Bukkit}.
 */
public final class TyrianConfig {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final String DEFAULTS = "/tyrian/default-config.yml";
    private static volatile YamlConfiguration config;
    private static volatile boolean healthy;

    private TyrianConfig() {
    }

    public static Path file() {
        return Path.of(System.getProperty("tyrian.config", "tyrian.yml"));
    }

    /** Loads the file. On a syntax error the previous (or default) values stay active and the file is left alone. */
    public static synchronized boolean load() {
        final YamlConfiguration defaults = readDefaults();
        final YamlConfiguration loaded = new YamlConfiguration();
        loaded.options().parseComments(true);
        final Path file = file();
        final boolean exists = Files.exists(file);
        if (exists) {
            try {
                loaded.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
            } catch (final IOException | InvalidConfigurationException ex) {
                LOGGER.error("Could not read {}. Keeping the {} settings until it is fixed.", file, config == null ? "default" : "previous", ex);
                if (config == null) {
                    config = defaults;
                }
                healthy = false;
                return false;
            }
        }
        healthy = true;

        boolean changed = !exists;
        if (loaded.isSet("performance.distant-mobs")) { // replaced by idle-mobs in 1.5.0
            loaded.set("performance.distant-mobs", null);
            changed = true;
        }
        for (final String key : defaults.getKeys(true)) {
            if (defaults.isConfigurationSection(key)) {
                if (!loaded.isSet(key)) {
                    loaded.createSection(key);
                    loaded.setComments(key, defaults.getComments(key));
                    changed = true;
                }
            } else if (!loaded.isSet(key)) {
                loaded.set(key, defaults.get(key));
                loaded.setComments(key, defaults.getComments(key));
                changed = true;
            }
        }
        if (!exists) {
            loaded.options().setHeader(defaults.options().getHeader());
        }
        loaded.setDefaults(defaults);
        config = loaded;
        if (changed) {
            save();
        }
        return true;
    }

    private static YamlConfiguration readDefaults() {
        final YamlConfiguration defaults = new YamlConfiguration();
        defaults.options().parseComments(true);
        try (InputStream in = TyrianConfig.class.getResourceAsStream(DEFAULTS)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled " + DEFAULTS);
            }
            defaults.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (final IOException | InvalidConfigurationException ex) {
            throw new IllegalStateException("Broken bundled " + DEFAULTS, ex);
        }
        return defaults;
    }

    public static synchronized void save() {
        try {
            Files.writeString(file(), config.saveToString(), StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            LOGGER.error("Could not save {}", file(), ex);
        }
    }

    /** False while the file on disk has a syntax error. */
    public static boolean healthy() {
        return healthy;
    }

    private static YamlConfiguration get() {
        if (config == null) {
            load();
        }
        return config;
    }

    public static void set(final String path, final Object value) {
        get().set(path, value);
    }

    public static boolean bool(final String path) {
        return get().getBoolean(path);
    }

    public static int integer(final String path, final int min, final int max) {
        return Math.clamp(get().getInt(path), min, max);
    }

    public static double decimal(final String path, final double min, final double max) {
        final double value = get().getDouble(path);
        return Double.isFinite(value) ? Math.clamp(value, min, max) : min;
    }

    public static String string(final String path) {
        final String value = get().getString(path);
        return value == null ? "" : value;
    }

    public static String defaultString(final String path) {
        final org.bukkit.configuration.Configuration defaults = get().getDefaults();
        return defaults == null ? null : defaults.getString(path);
    }

    /** One of a few words. YAML turns an unquoted off into false, so that is accepted too. */
    public static String mode(final String path, final List<String> options, final String fallback) {
        final String value = string(path).trim().toLowerCase(Locale.ROOT);
        return value.equals("false") ? "off" : options.contains(value) ? value : fallback;
    }

    public static List<String> list(final String path) {
        return get().getStringList(path);
    }

    /** Lower-cased, trimmed entries. */
    public static List<String> names(final String path) {
        return get().getStringList(path).stream().map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).toList();
    }
}
