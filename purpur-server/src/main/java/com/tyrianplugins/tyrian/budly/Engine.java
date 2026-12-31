package com.tyrianplugins.tyrian.budly;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import com.tyrianplugins.tyrian.security.PluginScanner;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;

/**
 * The part of BuDly that simulates every movement of a player. It is GrimAC (GPLv3), built by scripts/budly-engine/build.sh,
 * stored inside the server jar and loaded like a plugin. It only reports: what happens then is decided by {@link BuDly}.
 */
public final class Engine implements Listener {

    /** Something that is impossible in the real game. */
    record Flag(UUID player, String check, String details) {
    }

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final String RESOURCE = "/tyrian/budly-engine.jar";
    private static final String NAME = "BuDly";
    private static final Path FOLDER = Path.of("cache", "tyrian");
    private static final int MAX_WAITING = 5000;

    private static volatile boolean active;
    /** True: results are only written down, players are not pulled back. */
    private static volatile boolean onlyReport = true;
    private static volatile Set<UUID> ignored = Set.of();
    private static final ConcurrentLinkedQueue<Flag> FLAGS = new ConcurrentLinkedQueue<>();

    /** Called while the server collects its plugins. Never stops the start. */
    public static List<Path> with(final List<Path> files) {
        try {
            if (!TyrianConfig.bool("budly.enabled") || !TyrianConfig.bool("budly.engine")) {
                return files;
            }
            if (PluginScanner.isInstalled("GrimAC")) {
                LOGGER.info("[BuDly] GrimAC is installed as a plugin, so the built-in engine stays off");
                return files;
            }
            final Path jar = unpack();
            if (jar == null) {
                LOGGER.warn("[BuDly] This build has no engine, only the simple checks run");
                return files;
            }
            final List<Path> all = new ArrayList<>(files);
            all.add(jar);
            return all;
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("[BuDly] Could not load the engine, only the simple checks run", ex);
            return files;
        }
    }

    private static Path unpack() throws IOException {
        final byte[] data;
        try (InputStream in = Engine.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return null;
            }
            data = in.readAllBytes();
        }
        final String hash;
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data), 0, 6);
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
        Files.createDirectories(FOLDER);
        final Path jar = FOLDER.resolve(NAME + "-" + hash + ".jar");
        try (Stream<Path> old = Files.list(FOLDER)) {
            for (final Path file : old.filter(path -> path.getFileName().toString().startsWith(NAME + "-") && !path.equals(jar)).toList()) {
                Files.deleteIfExists(file);
            }
        }
        // Always written again: nobody can swap the file for another one.
        Files.write(jar, data);
        return jar;
    }

    static boolean active() {
        return active;
    }

    static void update(final boolean report, final Set<UUID> without) {
        onlyReport = report;
        ignored = without;
    }

    static Flag poll() {
        return FLAGS.poll();
    }

    @EventHandler
    public void onEnable(final PluginEnableEvent event) {
        if (event.getPlugin().getName().equals(NAME)) {
            this.connect(event.getPlugin());
        }
    }

    /** The engine has its own class loader, so its event is only known by name here. */
    private void connect(final Plugin plugin) {
        try {
            final ClassLoader loader = plugin.getClass().getClassLoader();
            final Class<? extends Event> type = loader.loadClass("ac.grim.grimac.api.events.FlagEvent").asSubclass(Event.class);
            final Method user = type.getMethod("getUser");
            final Method check = type.getMethod("getCheck");
            final Method verbose = type.getMethod("getVerbose");
            final Method id = user.getReturnType().getMethod("getUniqueId");
            final Method name = check.getReturnType().getMethod("getCheckName");
            Bukkit.getPluginManager().registerEvent(type, new Listener() { }, EventPriority.MONITOR, (listener, event) -> {
                if (!type.isInstance(event)) {
                    return;
                }
                try {
                    final UUID player = (UUID) id.invoke(user.invoke(event));
                    final boolean skip = ignored.contains(player);
                    if (!skip && FLAGS.size() < MAX_WAITING) {
                        FLAGS.add(new Flag(player, (String) name.invoke(check.invoke(event)), String.valueOf(verbose.invoke(event))));
                    }
                    if (skip || onlyReport) {
                        ((Cancellable) event).setCancelled(true);
                    }
                } catch (final ReflectiveOperationException ex) {
                    throw new IllegalStateException(ex);
                }
            }, TyrianPlugin.INSTANCE, true);
            active = true;
            LOGGER.info("[BuDly] The engine is running (GrimAC {})", plugin.getPluginMeta().getVersion());
        } catch (final ReflectiveOperationException ex) {
            HandlerList.unregisterAll(this);
            LOGGER.error("[BuDly] The engine does not fit, only the simple checks run", ex);
        }
    }
}
