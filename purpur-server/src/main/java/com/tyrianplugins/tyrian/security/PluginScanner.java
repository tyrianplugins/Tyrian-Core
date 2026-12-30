package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import com.tyrianplugins.tyrian.TyrianConfig;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;

/**
 * Static check of plugin jars before any of their code can run. It never executes anything from a jar.
 * <p>
 * This is a heuristic: a report is a reason to look closer, and a clean result is not proof that a jar is safe.
 */
public final class PluginScanner {

    /** Raise when rules change, so cached verdicts are thrown away. */
    static final int RULES = 1;
    static final String QUARANTINE = ".tyrian-quarantine";
    private static final String CACHE = ".tyrian-scan.tsv";
    private static final Logger LOGGER = LogUtils.getClassLogger();
    /** Limits against zip bombs. */
    private static final int MAX_ENTRY = 32 * 1024 * 1024;
    private static final long MAX_TOTAL = 1024L * 1024 * 1024;
    private static final int MAX_NESTING = 3;
    private static final Pattern VERSION = Pattern.compile("(?m)^version:\\s*['\"]?([^'\"\\r\\n]+)");

    /**
     * Publicly documented indicators of Minecraft malware families, matched against string constants.
     * Reported but never quarantined, because anti-malware plugins contain these strings too.
     */
    private static final Map<String, String> SIGNATURES = Map.of(
        "85.217.144.130", "fractureiser",
        "files-8ie.pages.dev", "fractureiser",
        "skyrage.de", "Skyrage",
        "plugin-config.bin", "Skyrage"
    );
    /** Classes that only exist in infected jars. These count as known malware. */
    private static final Map<String, String> CLASS_SIGNATURES = Map.of(
        "dev/neko/nekoclient/", "fractureiser",
        "javassist/PingMessage", "javassist backdoor",
        "javassist/ResponseContainer", "javassist backdoor",
        "com/thiccindustries/debugger/", "Thicc Industries backdoor"
    );

    public record Verdict(String hash, String version, int score, String malware, List<String> findings) {
    }

    private record Cached(String hash, String version, int rules, int score, String findings) {
    }

    private PluginScanner() {
    }

    /** Hook in PluginInitializerManager#load, before jars are opened. Must never stop the server from starting. */
    public static void beforePluginLoad(final Path plugins, final Path updates) {
        try {
            if (!TyrianConfig.bool("security.plugin-scanner.enabled")) {
                return;
            }
            Alerts.reload();
            if (updates != null) {
                scanDirectory(updates, false);
            }
            scanDirectory(plugins, true);
        } catch (final Throwable ex) {
            LOGGER.error("Plugin scan failed, plugins load unchecked", ex);
        }
    }

    /** Returns the verdicts of all jars that were scanned now, i.e. that are new or changed. */
    static Map<String, Verdict> scanDirectory(final Path directory, final boolean track) throws IOException {
        final Map<String, Verdict> scanned = new TreeMap<>();
        if (!Files.isDirectory(directory)) {
            return scanned;
        }
        final Path cacheFile = directory.resolve(CACHE);
        final Map<String, Cached> before = track ? readCache(cacheFile) : Map.of();
        final Map<String, Cached> after = new TreeMap<>();
        final int reportScore = TyrianConfig.integer("security.plugin-scanner.report-score", 1, 1000);
        final List<Path> jars;
        try (Stream<Path> files = Files.list(directory)) {
            jars = files.filter(path -> path.getFileName().toString().endsWith(".jar") && Files.isRegularFile(path)).sorted().toList();
        }

        final long start = System.nanoTime();
        for (final Path jar : jars) {
            final String name = jar.getFileName().toString();
            final String hash = sha256(jar);
            final Cached old = before.get(name);
            if (old != null && old.hash.equals(hash) && old.rules == RULES) {
                if (old.score >= reportScore) {
                    LOGGER.warn("[Security] {} is still suspicious (score {}): {}", name, old.score, old.findings);
                }
                after.put(name, old);
                continue;
            }

            final Verdict verdict = scan(jar, hash);
            scanned.put(name, verdict);
            if (verdict.malware != null && TyrianConfig.bool("security.plugin-scanner.quarantine-known-malware")) {
                final Path target = Files.createDirectories(directory.resolve(QUARANTINE)).resolve(name + ".blocked");
                Files.move(jar, target, StandardCopyOption.REPLACE_EXISTING);
                Alerts.send("Known malware quarantined", name + " matches " + verdict.malware + ". Moved to " + target
                    + ". It may have infected other jars: replace every plugin with a fresh download and change your passwords.");
                continue;
            }
            if (verdict.malware != null) {
                Alerts.send("Known malware", name + " matches " + verdict.malware);
            } else if (verdict.score >= reportScore) {
                Alerts.send("Suspicious plugin jar", name + " (score " + verdict.score + "): " + String.join("; ", verdict.findings));
            }
            if (old != null && !old.hash.equals(hash) && !verdict.version.isEmpty() && old.version.equals(verdict.version)
                && TyrianConfig.bool("security.plugin-scanner.detect-tampering")) {
                Alerts.send("Plugin jar changed", name + " has different content but still says version " + verdict.version
                    + ". Fine if you replaced it yourself, otherwise treat it as infected.");
            }
            after.put(name, new Cached(hash, verdict.version, RULES, verdict.score, String.join("; ", verdict.findings)));
        }
        if (track && !after.equals(before)) {
            writeCache(cacheFile, after);
        }
        if (!scanned.isEmpty()) {
            LOGGER.info("Scanned {} new or changed plugin jars in {} ms", scanned.size(), (System.nanoTime() - start) / 1_000_000);
        }
        return scanned;
    }

    // ---- scanning ----

    static Verdict scan(final Path jar, final String hash) {
        final Collector collector = new Collector();
        // ZipFile reads the same central directory as the plugin class loader, so nothing can be hidden from us that would load.
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (final Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements() && !collector.full(); ) {
                final ZipEntry entry = entries.nextElement();
                try (InputStream in = zip.getInputStream(entry)) {
                    if (in != null) {
                        collector.entry(entry.getName(), in.readNBytes(MAX_ENTRY), 0);
                    }
                }
            }
        } catch (final IOException | IllegalArgumentException ex) { // IllegalArgumentException: broken entry names
            collector.add("unreadable", 2, "the archive is damaged or deliberately malformed");
        }
        return collector.verdict(hash);
    }

    private static final class Collector {
        private final Map<String, Integer> scores = new LinkedHashMap<>();
        private final Map<String, String> texts = new LinkedHashMap<>();
        private String version = "";
        private String malware;
        private long total;

        /** Each rule counts once per jar, so a big plugin does not score higher just for being big. */
        void add(final String rule, final int score, final String text) {
            this.scores.putIfAbsent(rule, score);
            this.texts.putIfAbsent(rule, text);
        }

        Verdict verdict(final String hash) {
            final int score = this.scores.values().stream().mapToInt(Integer::intValue).sum() + (this.malware != null ? 100 : 0);
            return new Verdict(hash, this.version, score, this.malware, new ArrayList<>(this.texts.values()));
        }

        boolean full() {
            return this.total > MAX_TOTAL;
        }

        void nested(final byte[] archive, final int depth) throws IOException {
            final ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive));
            for (ZipEntry entry = zip.getNextEntry(); entry != null && !this.full(); entry = zip.getNextEntry()) {
                this.entry(entry.getName(), zip.readNBytes(MAX_ENTRY), depth);
            }
        }

        void entry(final String name, final byte[] data, final int depth) throws IOException {
            this.total += data.length;
            if (this.full()) {
                this.add("bomb", 5, "unpacks to more than 1 GB");
                return;
            }
            if (name.equals("plugin-config.bin")) {
                this.malware = "Skyrage";
            }
            final int magic = data.length < 8 ? 0 : (data[0] & 0xFF) << 24 | (data[1] & 0xFF) << 16 | (data[2] & 0xFF) << 8 | data[3] & 0xFF;
            if (magic == 0xCAFEBABE) {
                if (name.endsWith(".class/")) {
                    this.add("folder-class", 5, "class disguised as a folder: " + name);
                } else if (!name.endsWith(".class") && !name.endsWith(".classdata") && !name.endsWith(".clazz")) {
                    this.add("hidden-class", 5, "class file hidden as " + name);
                }
                this.type(data);
            } else if (magic == 0x504B0304 && depth < MAX_NESTING) {
                if (!name.endsWith(".jar") && !name.endsWith(".zip") && !name.endsWith(".jarinjar")) {
                    this.add("hidden-archive", 3, "archive hidden as " + name);
                }
                this.nested(data, depth + 1);
            } else if (depth == 0 && (name.equals("plugin.yml") || name.equals("paper-plugin.yml"))) {
                final Matcher matcher = VERSION.matcher(new String(data, StandardCharsets.UTF_8));
                if (matcher.find()) {
                    this.version = matcher.group(1).trim();
                }
            }
        }

        private void type(final byte[] data) {
            try {
                new ClassReader(data).accept(new Inspector(this), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            } catch (final RuntimeException ex) {
                this.add("broken-class", 2, "contains classes that crash analysis tools");
            }
        }

        void className(final String name) {
            CLASS_SIGNATURES.forEach((prefix, family) -> {
                if (name.startsWith(prefix)) {
                    this.malware = family;
                }
            });
        }

        void constant(final Object value) {
            if (!(value instanceof final String text)) {
                return;
            }
            SIGNATURES.forEach((needle, family) -> {
                if (text.contains(needle)) {
                    this.add("signature-" + family, 8, "mentions an address or file used by the " + family + " malware");
                }
            });
            if (text.contains("/api/webhooks/")) {
                this.add("webhook", 2, "contains a fixed Discord webhook");
            }
            if (text.contains("pastebin.com/raw") || text.contains("api.telegram.org/bot")) {
                this.add("remote-control", 3, "talks to " + (text.contains("pastebin") ? "pastebin" : "a Telegram bot"));
            }
        }

        void call(final String caller, final String owner, final String method, final String descriptor) {
            if (owner.equals("java/lang/Runtime") && method.equals("exec") || owner.equals("java/lang/ProcessBuilder") && method.equals("start")) {
                this.add("process", 4, "starts system processes in " + caller);
            } else if (method.equals("setOp") && descriptor.equals("(Z)V")) {
                this.add("op", 3, "changes operator status in " + caller);
            } else if (method.equals("defineClass") && descriptor.contains("[B")) {
                this.add("define-class", 2, "creates classes at runtime in " + caller);
            } else if (owner.equals("java/lang/System") && (method.equals("load") || method.equals("loadLibrary"))) {
                this.add("native", 1, "loads native code in " + caller);
            } else if (owner.equals("java/net/ServerSocket") && method.equals("<init>")) {
                this.add("listen", 1, "opens its own network port in " + caller);
            } else if (owner.equals("java/net/URLClassLoader") && method.equals("<init>")) {
                this.add("loader", 1, "loads extra jars in " + caller);
            } else if (owner.equals("java/util/jar/JarOutputStream") && method.equals("<init>")) {
                this.add("write-jar", 3, "writes jar files in " + caller);
            }
        }
    }

    private static final class Inspector extends ClassVisitor {
        private final Collector out;
        private String name = "?";

        Inspector(final Collector out) {
            super(Opcodes.ASM9);
            this.out = out;
        }

        @Override
        public void visit(final int version, final int access, final String name, final String signature, final String superName, final String[] interfaces) {
            this.name = name.replace('/', '.');
            this.out.className(name);
        }

        @Override
        public FieldVisitor visitField(final int access, final String name, final String descriptor, final String signature, final Object value) {
            this.out.constant(value);
            return null;
        }

        @Override
        public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitLdcInsn(final Object value) {
                    Inspector.this.out.constant(value);
                }

                @Override
                public void visitMethodInsn(final int opcode, final String owner, final String method, final String descriptor, final boolean isInterface) {
                    Inspector.this.out.call(Inspector.this.name, owner, method, descriptor);
                }
            };
        }
    }

    // ---- files ----

    static String sha256(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] buffer = new byte[65536];
            for (int read = in.read(buffer); read > 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, Cached> readCache(final Path file) {
        final Map<String, Cached> cache = new TreeMap<>();
        if (!Files.exists(file)) {
            return cache;
        }
        try {
            for (final String line : Files.readAllLines(file)) {
                final String[] parts = line.split("\t", 6);
                if (parts.length == 6) {
                    cache.put(parts[0], new Cached(parts[1], parts[2], Integer.parseInt(parts[3]), Integer.parseInt(parts[4]), parts[5]));
                }
            }
        } catch (final IOException | NumberFormatException ex) {
            LOGGER.warn("Ignoring unreadable scan cache {}", file);
            cache.clear();
        }
        return cache;
    }

    private static void writeCache(final Path file, final Map<String, Cached> cache) throws IOException {
        final List<String> lines = new ArrayList<>();
        cache.forEach((name, c) -> lines.add(String.join("\t", clean(name), c.hash, clean(c.version), String.valueOf(c.rules), String.valueOf(c.score), clean(c.findings))));
        Files.write(file, lines);
    }

    private static String clean(final String text) {
        return text.replaceAll("\\p{Cntrl}", " ");
    }
}
