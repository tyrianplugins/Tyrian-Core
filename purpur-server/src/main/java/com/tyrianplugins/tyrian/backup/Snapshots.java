package com.tyrianplugins.tyrian.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Backups are plain folders that look complete. Files that did not change since the last backup are the same file on the
 * disk (a hard link), so they need no space. Only this class writes there, and it never changes a file after copying it.
 */
final class Snapshots {

    static final String LIST = "worlds.txt";
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final String UNFINISHED = ".unfinished";
    private static final String REPLACED = "replaced-";

    record Result(String name, int files, int copied, long copiedBytes) {
    }

    private final Path root;

    Snapshots(final Path root) {
        this.root = root;
    }

    Path folder(final String name) {
        return this.root.resolve(name);
    }

    /** Oldest first. */
    List<String> names() throws IOException {
        if (!Files.isDirectory(this.root)) {
            return List.of();
        }
        try (Stream<Path> folders = Files.list(this.root)) {
            return folders.filter(folder -> Files.exists(folder.resolve(LIST))).map(folder -> folder.getFileName().toString())
                .filter(name -> !name.endsWith(UNFINISHED) && !name.startsWith(REPLACED)).sorted().toList();
        }
    }

    /** When the newest backup was made, 0 if there is none. */
    long newest() throws IOException {
        final List<String> names = this.names();
        try {
            return names.isEmpty() ? 0 : LocalDateTime.parse(names.getLast(), NAME).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (final DateTimeParseException ex) {
            return 0; // renamed by hand
        }
    }

    /** @param worlds folders relative to base, such as "world" */
    Result create(final Path base, final List<String> worlds, final long keepFree) throws IOException {
        Files.createDirectories(this.root);
        this.removeUnfinished();
        final List<String> before = this.names();
        final Path previous = before.isEmpty() ? null : this.folder(before.getLast());
        final String name = LocalDateTime.now().format(NAME);
        final Path target = this.folder(name + UNFINISHED);
        final int[] files = new int[2];
        final long[] bytes = new long[1];
        try {
            for (final String world : worlds) {
                final Path source = base.resolve(world);
                Files.walkFileTree(source, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(final Path directory, final BasicFileAttributes attributes) throws IOException {
                        Files.createDirectories(target.resolve(world).resolve(source.relativize(directory)));
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(final Path file, final BasicFileAttributes attributes) throws IOException {
                        if (!attributes.isRegularFile() || file.getFileName().toString().equals("session.lock")) {
                            return FileVisitResult.CONTINUE;
                        }
                        final Path relative = source.relativize(file);
                        final Path copy = target.resolve(world).resolve(relative);
                        final Path old = previous == null ? null : previous.resolve(world).resolve(relative);
                        files[0]++;
                        if (old == null || !same(old, attributes) || !link(copy, old)) {
                            if (Files.getFileStore(target).getUsableSpace() - attributes.size() < keepFree) {
                                throw new IOException("Not enough free space on the disk");
                            }
                            copy(file, copy);
                            files[1]++;
                            bytes[0] += attributes.size();
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(final Path file, final IOException ex) throws IOException {
                        if (ex instanceof NoSuchFileException) {
                            return FileVisitResult.CONTINUE; // a temporary file that is gone again
                        }
                        throw ex;
                    }
                });
            }
            Files.write(target.resolve(LIST), worlds, StandardCharsets.UTF_8);
            Files.move(target, this.folder(name));
        } catch (final IOException | RuntimeException ex) {
            delete(target);
            throw ex;
        }
        return new Result(name, files[0], files[1], bytes[0]);
    }

    private static boolean same(final Path old, final BasicFileAttributes now) throws IOException {
        if (!Files.isRegularFile(old)) {
            return false;
        }
        final BasicFileAttributes then = Files.readAttributes(old, BasicFileAttributes.class);
        return then.size() == now.size() && then.lastModifiedTime().toMillis() == now.lastModifiedTime().toMillis();
    }

    private static boolean link(final Path copy, final Path old) {
        try {
            Files.createLink(copy, old);
            return true;
        } catch (final IOException | UnsupportedOperationException ex) {
            return false; // this disk has no hard links: copy
        }
    }

    /** The server may write to the file meanwhile, so copy again until it stayed the same from start to end. */
    private static void copy(final Path file, final Path copy) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                final BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class);
                Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                final BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class);
                if (before.size() == after.size() && before.lastModifiedTime().equals(after.lastModifiedTime()) && Files.size(copy) == after.size()) {
                    return;
                }
            } catch (final NoSuchFileException ex) {
                Files.deleteIfExists(copy);
                return;
            }
            if (attempt == 9) {
                throw new IOException(file + " changes all the time");
            }
            try {
                Thread.sleep(500);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted", ex);
            }
        }
    }

    /** Deletes the oldest ones. */
    int prune(final int keep) throws IOException {
        final List<String> names = this.names();
        final int surplus = Math.max(0, names.size() - keep);
        for (final String name : names.subList(0, surplus)) {
            delete(this.folder(name));
        }
        return surplus;
    }

    /**
     * Puts a backup in place of the current worlds, which are moved aside and not deleted. Must run before the worlds are opened.
     * Everything is copied first, so running out of space changes nothing. Can be repeated after a crash.
     */
    Path restore(final Path base, final String name) throws IOException {
        final Path backup = this.folder(name);
        final List<String> worlds = new ArrayList<>();
        for (final String world : Files.readAllLines(backup.resolve(LIST), StandardCharsets.UTF_8)) {
            if (!base.resolve(world).normalize().startsWith(base.normalize()) || base.resolve(world).normalize().equals(base.normalize())) {
                throw new IOException("Strange world folder in the backup: " + world);
            }
            worlds.add(world);
        }
        try {
            for (final String world : worlds) {
                delete(fresh(base, world));
                copyTree(backup.resolve(world), fresh(base, world));
            }
        } catch (final IOException ex) {
            for (final String world : worlds) {
                delete(fresh(base, world));
            }
            throw ex;
        }
        final Path aside = this.folder(REPLACED + LocalDateTime.now().format(NAME));
        try {
            for (final String world : worlds) {
                final Path current = base.resolve(world);
                if (Files.exists(current)) {
                    final Path kept = aside.resolve(world);
                    Files.createDirectories(kept.getParent());
                    Files.move(current, kept);
                }
                Files.move(fresh(base, world), current);
            }
        } catch (final IOException ex) {
            // Starting now would create an empty world in place of the missing one.
            throw new IllegalStateException("Only some worlds were replaced. The old ones are in " + aside + ". Start again to repeat it", ex);
        }
        return aside;
    }

    private static Path fresh(final Path base, final String world) {
        final Path folder = base.resolve(world);
        return folder.resolveSibling(folder.getFileName() + ".tyrian-restoring");
    }

    private static void copyTree(final Path from, final Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (final Path file : (Iterable<Path>) files::iterator) {
                final Path copy = to.resolve(from.relativize(file));
                if (Files.isDirectory(file)) {
                    Files.createDirectories(copy);
                } else {
                    Files.copy(file, copy, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    private void removeUnfinished() throws IOException {
        try (Stream<Path> folders = Files.list(this.root)) {
            for (final Path folder : folders.filter(path -> path.getFileName().toString().endsWith(UNFINISHED)).toList()) {
                delete(folder);
            }
        }
    }

    static void delete(final Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return;
        }
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(final Path file, final BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(final Path directory, final IOException ex) throws IOException {
                if (ex != null) {
                    throw ex;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
