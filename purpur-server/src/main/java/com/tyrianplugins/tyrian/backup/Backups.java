package com.tyrianplugins.tyrian.backup;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import com.tyrianplugins.tyrian.security.Alerts;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.slf4j.Logger;

/** World backups on a schedule. Saving runs in the game, copying does not. */
public final class Backups implements Runnable {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path WANTED = Path.of(".tyrian-restore");
    private static volatile Backups running;

    private static final long FIRST = 10 * 60_000L;
    private static final long RETRY = 30 * 60_000L;
    private final long started = System.currentTimeMillis();
    private long lastTry;
    private boolean playersSince;
    private final Map<World, Boolean> autoSave = new HashMap<>();

    private static Snapshots snapshots() {
        return new Snapshots(Path.of(TyrianConfig.string("backups.folder").isBlank() ? "tyrian-backups" : TyrianConfig.string("backups.folder").trim()));
    }

    /** Called before anything opens the worlds. */
    public static void restoreIfWanted() {
        if (!Files.exists(WANTED)) {
            return;
        }
        try {
            final String name = Files.readString(WANTED).trim();
            LOGGER.info("[Backups] Restoring {} ...", name);
            final Path aside = snapshots().restore(Path.of("").toAbsolutePath(), name);
            LOGGER.info("[Backups] Restored {}. The worlds from before are in {}, delete them when you do not need them", name, aside);
            Files.delete(WANTED);
        } catch (final IOException ex) {
            LOGGER.error("[Backups] Could not restore the backup. Nothing was changed, the server starts with the current worlds", ex);
            try {
                Files.deleteIfExists(WANTED);
            } catch (final IOException ignored) {
                // tried again on the next start
            }
        }
    }

    public static List<String> names() throws IOException {
        return snapshots().names();
    }

    /** Remembers the wish. The next start does the work. */
    public static void requestRestore(final String name) throws IOException {
        Files.writeString(WANTED, name);
    }

    public static boolean isRunning() {
        return running != null;
    }

    /** Once per minute. */
    @Override
    public void run() {
        this.playersSince |= !Bukkit.getOnlinePlayers().isEmpty();
        final int hours = TyrianConfig.integer("backups.every-hours", 0, 24 * 365);
        final long now = System.currentTimeMillis();
        if (!TyrianConfig.bool("backups.enabled") || hours == 0 || isRunning() || !this.playersSince) {
            return; // nothing changes without players
        }
        if (now - this.started < FIRST || now - this.lastTry < RETRY) {
            return;
        }
        try {
            if (now - snapshots().newest() >= hours * 3_600_000L) {
                this.create(text -> { });
            }
        } catch (final IOException ex) {
            this.lastTry = now;
            LOGGER.error("[Backups] Could not read the backup folder", ex);
        }
    }

    /** Must be called on the main thread. The answer comes on another one. */
    public boolean create(final Consumer<String> answer) {
        if (isRunning()) {
            return false;
        }
        running = this;
        this.lastTry = System.currentTimeMillis();
        this.playersSince = false;
        final Path base = Path.of("").toAbsolutePath();
        final List<String> folders = new ArrayList<>();
        final List<ServerLevel> levels = new ArrayList<>();
        final long start = System.nanoTime();
        try {
            Bukkit.savePlayers();
            for (final World world : Bukkit.getWorlds()) {
                final Path folder = world.getWorldFolder().toPath().toAbsolutePath().normalize();
                if (!folder.startsWith(base)) {
                    LOGGER.warn("[Backups] {} is outside of the server folder and is not backed up", world.getName());
                    continue;
                }
                this.autoSave.put(world, world.isAutoSave());
                world.save();
                world.setAutoSave(false);
                final String relative = base.relativize(folder).toString().replace('\\', '/');
                // Some worlds lie inside the folder of another one.
                if (folders.stream().noneMatch(other -> relative.equals(other) || relative.startsWith(other + "/"))) {
                    folders.removeIf(other -> other.startsWith(relative + "/"));
                    folders.add(relative);
                }
                levels.add(((CraftWorld) world).getHandle());
            }
        } catch (final RuntimeException ex) {
            this.finish();
            throw ex;
        }
        final long pause = (System.nanoTime() - start) / 1_000_000;
        final int keep = TyrianConfig.integer("backups.keep", 1, 10_000);
        final long free = TyrianConfig.integer("backups.keep-free-gb", 0, 100_000) * 1024L * 1024 * 1024;
        final Thread worker = new Thread(() -> this.copy(base, folders, levels, keep, free, pause, answer), "Tyrian Backup");
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
        return true;
    }

    private void copy(final Path base, final List<String> folders, final List<ServerLevel> levels, final int keep, final long free, final long pause, final Consumer<String> answer) {
        String text;
        try {
            for (final ServerLevel level : levels) {
                MoonriseRegionFileIO.flush(level); // what was saved a moment ago may still wait to be written
            }
            final long start = System.nanoTime();
            final Snapshots snapshots = snapshots();
            final Snapshots.Result result = snapshots.create(base, folders, free);
            snapshots.prune(keep);
            text = "Backup " + result.name() + ": " + result.files() + " files, " + result.copied() + " of them new (" + result.copiedBytes() / (1024 * 1024) + " MB), copied in "
                + (System.nanoTime() - start) / 1_000_000_000 + " s. The game paused for " + pause + " ms";
            LOGGER.info("[Backups] {}", text);
        } catch (final IOException | RuntimeException ex) {
            text = "The backup failed: " + ex.getMessage();
            LOGGER.error("[Backups] {}", text, ex);
            Alerts.send("Backup failed", String.valueOf(ex.getMessage()));
        }
        final String result = text;
        if (TyrianPlugin.INSTANCE.isEnabled() && !Bukkit.isStopping()) {
            Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> {
                this.finish();
                answer.accept(result);
            });
        }
    }

    private void finish() {
        this.autoSave.forEach(World::setAutoSave);
        this.autoSave.clear();
        running = null;
    }

    /** The server saves everything while stopping, whatever autosave says. Only a half finished copy is lost. */
    public void stop() {
        this.autoSave.forEach(World::setAutoSave);
    }
}
