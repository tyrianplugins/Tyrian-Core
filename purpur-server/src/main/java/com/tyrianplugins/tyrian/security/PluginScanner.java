package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.io.UncheckedIOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final int RULES = 3;
    static final String QUARANTINE = ".tyrian-quarantine";
    private static final String CACHE = ".tyrian-scan.tsv";
    private static final Logger LOGGER = LogUtils.getClassLogger();
    /** Limits against zip bombs. */
    private static final int MAX_ENTRY = 32 * 1024 * 1024;
    private static final long MAX_TOTAL = 1024L * 1024 * 1024;
    private static final int MAX_NESTING = 3;
    private static final String BLOCKLIST = "blocked.txt";
    private static final String BACKUP = ".tyrian-backup";
    private static final Pattern NAME = Pattern.compile("(?m)^name:\\s*['\"]?([^'\"\\r\\n#]+)");
    private static final Pattern VERSION = Pattern.compile("(?m)^version:\\s*['\"]?([^'\"\\r\\n]+)");

    private static final int ORDINARY_LIMIT = 2;
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]+={0,2}");
    private static final Pattern BARE_URL = Pattern.compile("https?://(?!127\\.|0\\.|10\\.|192\\.168\\.|172\\.(?:1[6-9]|2\\d|3[01])\\.|169\\.254\\.)\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(?![\\d.])");
    /** IllIlIIl and names outside of the usual alphabet. Short names such as a, b, c are ordinary shrinking. */
    private static final Pattern CONFUSING = Pattern.compile("[Il1O0]{5,}|.*[^\\x20-\\x7E].*");
    /** Nobody needs these names as text unless the call is supposed to stay unseen. */
    private static final Set<String> HIDDEN_CALLS = Set.of("setOp", "java.lang.ProcessBuilder", "java/lang/ProcessBuilder");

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

    public record Verdict(String hash, String plugin, String version, int score, String malware, List<String> findings) {
    }

    private record Cached(String hash, String plugin, String version, int rules, int score, String findings) {
    }

    /** Jars as they were when the server started, by file name. */
    private static volatile Map<String, Cached> loaded = Map.of();
    private static volatile Path pluginDirectory = Path.of("plugins");

    private PluginScanner() {
    }

    /** Hook in PluginInitializerManager#load, before jars are opened. Must never stop the server from starting. */
    public static void beforePluginLoad(final Path plugins, final Path updates) {
        com.tyrianplugins.tyrian.backup.Backups.restoreIfWanted();
        try {
            pluginDirectory = plugins;
            Alerts.reload();
            Containment.reload();
            Firewall.reload();
            Firewall.install();
            IpPrivacy.reload();
            reload();
            MalwareList.load();
            if (!TyrianConfig.bool("security.plugin-scanner.enabled")) {
                return;
            }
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

        final Set<String> blocked = track ? blockedHashes(directory) : Set.of();
        final int rules = 31 * RULES + MalwareList.fingerprint();
        final long start = System.nanoTime();
        // Reading and scanning takes the time, so use all cores for it. The decisions below stay in order.
        final Map<Path, String> hashes = new ConcurrentHashMap<>();
        final Map<Path, Verdict> verdicts = new ConcurrentHashMap<>();
        try {
            jars.parallelStream().forEach(jar -> {
                try {
                    final String hash = sha256(jar);
                    hashes.put(jar, hash);
                    final Cached old = before.get(jar.getFileName().toString());
                    if (!blocked.contains(hash) && (old == null || !old.hash.equals(hash) || old.rules != rules)) {
                        verdicts.put(jar, scan(jar, hash));
                    }
                } catch (final IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });
        } catch (final UncheckedIOException ex) {
            throw ex.getCause();
        }
        for (final Path jar : jars) {
            final String name = jar.getFileName().toString();
            final String hash = hashes.get(jar);
            if (blocked.contains(hash)) {
                moveToQuarantine(directory, jar);
                Alerts.send("Blocked plugin", name + " was contained earlier and is not loaded. If that was a mistake: tyrian plugin restore <plugin>");
                continue;
            }
            final Cached old = before.get(name);
            if (old != null && old.hash.equals(hash) && old.rules == rules) {
                if (old.score >= reportScore) {
                    LOGGER.warn("[Security] {} is still suspicious (score {}): {}", name, old.score, old.findings);
                }
                after.put(name, old);
                continue;
            }

            final Verdict verdict = verdicts.get(jar);
            scanned.put(name, verdict);
            if (verdict.malware != null && TyrianConfig.bool("security.plugin-scanner.quarantine-known-malware")) {
                final Path target = moveToQuarantine(directory, jar);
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
            after.put(name, new Cached(hash, verdict.plugin, verdict.version, rules, verdict.score, String.join("; ", verdict.findings)));
        }
        if (track) {
            if (!after.equals(before)) {
                writeCache(cacheFile, after);
            }
            loaded = Map.copyOf(after);
            backup(directory, after);
        }
        if (!scanned.isEmpty()) {
            LOGGER.info("Scanned {} new or changed plugin jars in {} ms", scanned.size(), (System.nanoTime() - start) / 1_000_000);
        }
        return scanned;
    }

    public static void reload() {
        ProcessGuard.reload();
    }

    // ---- quarantine and backup ----

    /** Points of the jar a plugin came from. */
    static int scoreOf(final String plugin) {
        return loaded.values().stream().filter(jar -> jar.plugin.equalsIgnoreCase(plugin)).mapToInt(Cached::score).max().orElse(0);
    }

    private static Path moveToQuarantine(final Path directory, final Path jar) throws IOException {
        final Path target = Files.createDirectories(directory.resolve(QUARANTINE)).resolve(jar.getFileName() + ".blocked");
        return Files.move(jar, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Set<String> blockedHashes(final Path directory) throws IOException {
        final Path list = directory.resolve(QUARANTINE).resolve(BLOCKLIST);
        final Set<String> hashes = new HashSet<>();
        if (Files.exists(list)) {
            for (final String line : Files.readAllLines(list)) {
                hashes.add(line.split(" ", 2)[0]);
            }
        }
        return hashes;
    }

    /** Takes a running plugin's jar away and makes sure that it never loads again. Returns where it went, or null if there is no jar. */
    static Path quarantine(final String plugin) throws IOException {
        for (final Map.Entry<String, Cached> entry : loaded.entrySet()) {
            if (!entry.getValue().plugin.equalsIgnoreCase(plugin)) {
                continue;
            }
            final Path folder = Files.createDirectories(pluginDirectory.resolve(QUARANTINE));
            Files.writeString(folder.resolve(BLOCKLIST), entry.getValue().hash + " " + entry.getValue().plugin + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            final Path jar = pluginDirectory.resolve(entry.getKey());
            if (!Files.exists(jar)) {
                return null;
            }
            try {
                return moveToQuarantine(pluginDirectory, jar);
            } catch (final IOException ex) {
                // Windows locks jars in use. The block list moves it on the next start.
                LOGGER.warn("{} is still in use and will be moved on the next start", jar);
                return null;
            }
        }
        return null;
    }

    /** Console command. Puts a quarantined jar back for the next start. */
    public static boolean restore(final String plugin) throws IOException {
        final Path folder = pluginDirectory.resolve(QUARANTINE);
        if (!Files.isDirectory(folder)) {
            return false;
        }
        boolean found = false;
        final List<Path> jars;
        try (Stream<Path> files = Files.list(folder)) {
            jars = files.filter(path -> path.toString().endsWith(".jar.blocked")).toList();
        }
        for (final Path jar : jars) {
            final String hash = sha256(jar);
            if (scan(jar, hash).plugin.equalsIgnoreCase(plugin)) {
                final String name = jar.getFileName().toString();
                Files.move(jar, pluginDirectory.resolve(name.substring(0, name.length() - ".blocked".length())));
                final Path list = folder.resolve(BLOCKLIST);
                if (Files.exists(list)) {
                    Files.write(list, Files.readAllLines(list).stream().filter(line -> !line.startsWith(hash)).toList());
                }
                found = true;
            }
        }
        return found;
    }

    /** Keeps one clean copy per jar, so an infected one can be put back. */
    private static void backup(final Path directory, final Map<String, Cached> jars) throws IOException {
        if (!TyrianConfig.bool("security.containment.jar-backup")) {
            return;
        }
        final Path folder = Files.createDirectories(directory.resolve(BACKUP));
        final Set<String> wanted = new HashSet<>();
        for (final Map.Entry<String, Cached> entry : jars.entrySet()) {
            final Path copy = folder.resolve(entry.getValue().hash);
            wanted.add(entry.getValue().hash);
            if (!Files.exists(copy)) {
                final Path unfinished = folder.resolve("unfinished");
                Files.copy(directory.resolve(entry.getKey()), unfinished, StandardCopyOption.REPLACE_EXISTING);
                Files.move(unfinished, copy, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        try (Stream<Path> files = Files.list(folder)) {
            for (final Path file : files.filter(path -> !wanted.contains(path.getFileName().toString())).toList()) {
                Files.delete(file);
            }
        }
    }

    /**
     * Puts back jars whose content changed since the start although their version did not, which is how malware
     * spreads. A jar with a new version is an update by the owner and stays.
     */
    static List<String> restoreTampered() throws IOException {
        final List<String> restored = new ArrayList<>();
        for (final Map.Entry<String, Cached> entry : loaded.entrySet()) {
            final Path jar = pluginDirectory.resolve(entry.getKey());
            final Path copy = pluginDirectory.resolve(BACKUP).resolve(entry.getValue().hash);
            if (!Files.exists(jar) || !Files.exists(copy)) {
                continue;
            }
            final String hash = sha256(jar);
            if (!hash.equals(entry.getValue().hash) && scan(jar, hash).version.equals(entry.getValue().version) && sha256(copy).equals(entry.getValue().hash)) {
                moveToQuarantine(pluginDirectory, jar);
                Files.copy(copy, jar);
                restored.add(entry.getKey());
            }
        }
        return restored;
    }

    // ---- scanning ----

    static Verdict scan(final Path jar, final String hash) {
        final Collector collector = new Collector();
        collector.listed(hash);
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
        private String plugin = "";
        private String version = "";
        private String malware;
        private long total;
        private int confusing;
        private int ordinary;
        private String confusingExample = "";

        /** Each rule counts once per jar, so a big plugin does not score higher just for being big. */
        void add(final String rule, final int score, final String text) {
            this.scores.putIfAbsent(rule, score);
            this.texts.putIfAbsent(rule, text);
        }

        void listed(final String hash) {
            final String name = MalwareList.find(hash);
            if (name != null) {
                this.malware = name;
            }
        }

        Verdict verdict(final String hash) {
            final List<String> findings = this.findings();
            final int score = this.scores.values().stream().mapToInt(Integer::intValue).sum() + (this.malware != null ? 100 : 0) - Math.max(0, this.ordinary - ORDINARY_LIMIT);
            return new Verdict(hash, this.plugin, this.version, score, this.malware, findings);
        }

        private List<String> findings() {
            if (this.confusing >= 5) {
                this.add("names", 2, "uses names made to confuse, such as " + this.confusingExample);
            }
            final List<String> findings = new ArrayList<>();
            this.texts.forEach((rule, text) -> findings.add(text + " (+" + this.scores.get(rule) + ")"));
            return findings;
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
                    this.add("hidden-archive", 2, "archive hidden as " + name);
                }
                this.nested(data, depth + 1);
            } else if (depth == 0 && (name.equals("plugin.yml") || name.equals("paper-plugin.yml"))) {
                final String text = new String(data, StandardCharsets.UTF_8);
                final Matcher nameLine = NAME.matcher(text);
                if (nameLine.find()) {
                    this.plugin = nameLine.group(1).trim();
                }
                final Matcher versionLine = VERSION.matcher(text);
                if (versionLine.find()) {
                    this.version = versionLine.group(1).trim();
                }
            }
        }

        private void type(final byte[] data) {
            if (!MalwareList.isEmpty()) {
                this.listed(sha256(data)); // malware often copies the same class into many plugins
            }
            try {
                new ClassReader(data).accept(new Inspector(this), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            } catch (final RuntimeException ex) {
                this.add("broken-class", 2, "contains classes that crash analysis tools");
            }
        }

        void className(final String name) {
            final String simple = name.substring(name.lastIndexOf('/') + 1);
            if (CONFUSING.matcher(simple).matches()) {
                this.confusing++;
                this.confusingExample = simple;
            }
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
            if (HIDDEN_CALLS.contains(text)) {
                this.add("hidden-call", 4, "calls " + text + " in a hidden way");
            }
            if (BARE_URL.matcher(text).find()) {
                this.add("bare-url", 3, "contains a web address without a name");
            }
            final String decoded = decode(text);
            if (decoded != null) {
                this.add("encoded-url", 4, "hides a web address: " + (decoded.length() > 80 ? decoded.substring(0, 80) + "..." : decoded));
                if (!decoded.equals(text)) {
                    this.constant(decoded);
                }
            }
            if (text.contains("/api/webhooks/")) {
                this.add("webhook", 2, "contains a fixed Discord webhook");
            }
            if (text.contains("pastebin.com/raw") || text.contains("api.telegram.org/bot")) {
                this.add("remote-control", 3, "talks to " + (text.contains("pastebin") ? "pastebin" : "a Telegram bot"));
            }
        }

        /** Things that many good plugins, or the libraries inside them, do as well. All of them together count ORDINARY_LIMIT at most. */
        private void ordinary(final String rule, final String text) {
            if (this.scores.putIfAbsent(rule, 1) == null) {
                this.texts.put(rule, text);
                this.ordinary++;
            }
        }

        /** @param value the constant passed to setOp, or null if it is only known at runtime */
        void operator(final String caller, final Boolean value) {
            if (value == null) {
                this.ordinary("op-change", "changes operator status in " + caller);
            } else if (value) {
                this.add("op", 2, "gives operator in " + caller);
            }
        }

        /** The class both reads chat or commands and can hand out operator or start programs. */
        void trigger(final String caller) {
            this.add("trigger", 5, "can react to a chat message with operator or a program in " + caller);
        }

        void call(final String caller, final String owner, final String method, final String descriptor) {
            if (owner.equals("java/lang/Runtime") && method.equals("exec") || owner.equals("java/lang/ProcessBuilder") && method.equals("start")) {
                this.ordinary("process", "starts system processes in " + caller);
            } else if (method.equals("defineClass") && descriptor.contains("[B")) {
                this.ordinary("define-class", "creates classes at runtime in " + caller);
            } else if (owner.equals("java/lang/System") && (method.equals("load") || method.equals("loadLibrary"))) {
                this.ordinary("native", "loads native code in " + caller);
            } else if (owner.equals("java/net/ServerSocket") && method.equals("<init>")) {
                this.ordinary("listen", "opens its own network port in " + caller);
            } else if (owner.equals("java/net/URLClassLoader") && method.equals("<init>")) {
                this.ordinary("loader", "loads extra jars in " + caller);
            } else if (owner.equals("java/util/jar/JarOutputStream") && method.equals("<init>")) {
                this.ordinary("write-jar", "writes jar files in " + caller);
            }
        }
    }

    private static final class Inspector extends ClassVisitor {
        private final Collector out;
        private String name = "?";
        private boolean listens;
        private boolean powerful;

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
        public void visitEnd() {
            if (this.listens && this.powerful) {
                this.out.trigger(this.name);
            }
        }

        @Override
        public FieldVisitor visitField(final int access, final String name, final String descriptor, final String signature, final Object value) {
            this.out.constant(value);
            return null;
        }

        @Override
        public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
            this.listens |= descriptor.contains("Lorg/bukkit/event/player/AsyncPlayerChatEvent;") || descriptor.contains("Lio/papermc/paper/event/player/AsyncChatEvent;")
                || descriptor.contains("Lorg/bukkit/event/player/PlayerCommandPreprocessEvent;");
            return new MethodVisitor(Opcodes.ASM9) {
                /** The boolean constant that was put on the stack directly before, if any. */
                private Boolean constant;

                @Override
                public void visitInsn(final int opcode) {
                    this.constant = opcode == Opcodes.ICONST_0 ? Boolean.FALSE : opcode == Opcodes.ICONST_1 ? Boolean.TRUE : null;
                }

                @Override
                public void visitVarInsn(final int opcode, final int variable) {
                    this.constant = null;
                }

                @Override
                public void visitFieldInsn(final int opcode, final String owner, final String field, final String descriptor) {
                    this.constant = null;
                }

                @Override
                public void visitLdcInsn(final Object value) {
                    this.constant = null;
                    Inspector.this.out.constant(value);
                }

                @Override
                public void visitMethodInsn(final int opcode, final String owner, final String method, final String descriptor, final boolean isInterface) {
                    if (method.equals("setOp") && descriptor.equals("(Z)V")) {
                        Inspector.this.powerful |= Boolean.TRUE.equals(this.constant);
                        Inspector.this.out.operator(Inspector.this.name, this.constant);
                    }
                    this.constant = null;
                    Inspector.this.powerful |= owner.equals("java/lang/Runtime") && method.equals("exec") || owner.equals("java/lang/ProcessBuilder") && method.equals("start");
                    Inspector.this.out.call(Inspector.this.name, owner, method, descriptor);
                }
            };
        }
    }

    /** The text behind Base64 if it is a web address or a command to give operator, otherwise null. */
    static String decode(final String text) {
        if (text.length() < 16 || text.length() > 8192 || text.length() % 4 != 0 || !BASE64.matcher(text).matches()) {
            return null;
        }
        final String decoded = new String(Base64.getDecoder().decode(text), StandardCharsets.ISO_8859_1);
        for (int i = 0; i < decoded.length(); i++) {
            if (decoded.charAt(i) < 9 || decoded.charAt(i) > 126) {
                return null; // some other data
            }
        }
        final boolean suspicious = decoded.contains("http://") || decoded.contains("https://") || decoded.startsWith("op ") || decoded.startsWith("/op ");
        return suspicious && !decoded.contains("textures.minecraft.net") ? decoded : null; // player heads store their skin like this
    }

    // ---- information ----

    /** Whether the plugin folder holds this plugin. Works before anything is loaded. */
    public static boolean isInstalled(final String plugin) {
        return loaded.values().stream().anyMatch(jar -> jar.plugin.equalsIgnoreCase(plugin));
    }

    /** Lines for /tyrian plugin info. */
    static List<String> describe(final String plugin) {
        final List<String> lines = new ArrayList<>();
        loaded.forEach((file, jar) -> {
            if (jar.plugin.equalsIgnoreCase(plugin)) {
                lines.add("File: " + file);
                lines.add("SHA-256: " + jar.hash);
                lines.add("Jar scan: " + jar.score + " points");
                if (!jar.findings.isEmpty()) {
                    for (final String finding : jar.findings.split("; ")) {
                        lines.add("  " + finding);
                    }
                }
            }
        });
        return lines;
    }

    // ---- files ----

    private static String sha256(final byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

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
                final String[] parts = line.split("\t", 7);
                if (parts.length == 7) {
                    cache.put(parts[0], new Cached(parts[1], parts[2], parts[3], Integer.parseInt(parts[4]), Integer.parseInt(parts[5]), parts[6]));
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
        cache.forEach((name, c) -> lines.add(String.join("\t", clean(name), c.hash, clean(c.plugin), clean(c.version), String.valueOf(c.rules), String.valueOf(c.score), clean(c.findings))));
        Files.write(file, lines);
    }

    private static String clean(final String text) {
        return text.replaceAll("\\p{Cntrl}", " ");
    }
}
