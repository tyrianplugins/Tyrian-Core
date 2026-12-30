package com.tyrianplugins.tyrian;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import com.tyrianplugins.tyrian.combat.LegacyMath;
import com.tyrianplugins.tyrian.perf.LoadGovernor;
import com.tyrianplugins.tyrian.perf.SensingThrottle;
import com.tyrianplugins.tyrian.security.OpGuard;
import com.tyrianplugins.tyrian.security.PluginScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Paper's build only runs classes whose name ends in TestSuite. */
public class TyrianTestSuite {

    @TempDir
    Path dir;

    // ---- combat ----

    @Test
    void weaponsMatch18() {
        assertEquals(8, LegacyMath.weaponDamage("DIAMOND_SWORD"));
        assertEquals(5, LegacyMath.weaponDamage("WOODEN_SWORD"));
        assertEquals(7, LegacyMath.weaponDamage("DIAMOND_AXE"));
        assertEquals(5, LegacyMath.weaponDamage("IRON_PICKAXE"));
        assertEquals(-1, LegacyMath.weaponDamage("TRIDENT"));
        assertEquals(-1, LegacyMath.weaponDamage("DIAMOND_CHESTPLATE"));
        assertEquals(-1, LegacyMath.weaponDamage("DIAMOND_SPEAR"));
    }

    @Test
    void sharpnessAndStrength() {
        assertEquals(6.25F, LegacyMath.sharpness(3.0F, 5), 1e-5F); // modern V = 3.0, 1.8 V = 6.25
        assertEquals(1.0F, LegacyMath.sharpness(1.0F, 0), 1e-5F);
        assertEquals(8 * 2.3F, LegacyMath.strength(8 + 3, 1), 1e-4F);
    }

    @Test
    void fullDiamondBlocks80Percent() {
        // 10 damage, modern armor left 6, protection halved the rest
        final LegacyMath.Steps steps = LegacyMath.rebuild(10, new LegacyMath.Steps(-4, 0, -3, 0), 0, 20, 0);
        assertEquals(-8, steps.armor(), 1e-9);
        assertEquals(-1, steps.magic(), 1e-9);
        assertEquals(0, steps.absorption(), 1e-9);
    }

    @Test
    void swordBlockHalvesDamagePlusOne() {
        final LegacyMath.Steps steps = LegacyMath.rebuild(9, new LegacyMath.Steps(0, 0, 0, 0), 0.5, -1, 2);
        assertEquals(5, 9 + steps.armor(), 1e-9); // (9 + 1) / 2
        assertEquals(-2, steps.absorption(), 1e-9);
        assertEquals(0.5, LegacyMath.afterSwordBlock(0.5, 0.5), 1e-9); // blocking never adds damage
    }

    @Test
    void knockbackMatches18() {
        // attacker is at +x, victim stands still on the ground
        assertArrayEquals(new double[]{-0.4, 0.4 - 0.0784 / 2, 0}, LegacyMath.baseKnockback(new double[]{0, -0.0784, 0}, 1, 0, 1, 0.5, 0.4, 0.4, 0.4), 1e-9);
        // upward speed is capped
        assertEquals(0.4, LegacyMath.baseKnockback(new double[]{0, 0.4, 0}, 1, 0, 1, 0.5, 0.4, 0.4, 0.4)[1], 1e-9);
        // sprint hit = one level
        assertArrayEquals(new double[]{-0.9, 0.5, 0}, LegacyMath.extraKnockback(new double[]{-0.4, 0.4, 0}, 1, 0, 0.5, 0.5, 0.1), 1e-9);
    }

    // ---- performance ----

    @Test
    void sightThrottle() {
        SensingThrottle.interval = 3;
        int ticks = 0;
        for (int i = 0; i < 30; i++) {
            ticks += SensingThrottle.shouldTick(i, 7, false) ? 1 : 0;
            assertTrue(SensingThrottle.shouldTick(i, 7, true));
        }
        assertEquals(10, ticks);
        SensingThrottle.interval = 1;
    }

    @Test
    void governorIgnoresSpikes() throws Exception {
        final LoadGovernor governor = new LoadGovernor();
        final Method next = LoadGovernor.class.getDeclaredMethod("nextLevel", double.class, double.class, double.class, int.class);
        next.setAccessible(true);
        assertEquals(0, next.invoke(governor, 80.0, 42.0, 30.0, 3));
        assertEquals(0, next.invoke(governor, 20.0, 42.0, 30.0, 3));
        assertEquals(0, next.invoke(governor, 80.0, 42.0, 30.0, 3));
        assertEquals(1, next.invoke(governor, 80.0, 42.0, 30.0, 3));
    }

    // ---- security ----

    @Test
    void commandLabels() throws Exception {
        final Method label = OpGuard.class.getDeclaredMethod("label", String.class);
        label.setAccessible(true);
        for (final String command : new String[]{"op Steve", "/op Steve", " minecraft:op  Steve", "OP Steve"}) {
            assertEquals("op", label.invoke(null, command));
        }
    }

    @Test
    void approvedOperatorLines() throws Exception {
        final Method parse = com.tyrianplugins.tyrian.security.ApprovedOperators.class.getDeclaredMethod("parse", java.util.Collection.class);
        parse.setAccessible(true);
        final String id = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
        assertEquals(Map.of(java.util.UUID.fromString(id), "Notch"), parse.invoke(null, java.util.List.of(id + " Notch", "JustAName", "")));
        assertEquals(Map.of(java.util.UUID.fromString(id), "unknown"), parse.invoke(null, java.util.List.of(id)));
    }

    @Test
    void firewallHosts() throws Exception {
        final Class<?> firewall = Class.forName("com.tyrianplugins.tyrian.security.Firewall");
        final Method matches = firewall.getDeclaredMethod("matches", String.class, java.util.List.class);
        final Method local = firewall.getDeclaredMethod("isLocal", String.class);
        matches.setAccessible(true);
        local.setAccessible(true);
        assertEquals(true, matches.invoke(null, "api.github.com", java.util.List.of("github.com")));
        assertEquals(false, matches.invoke(null, "evilgithub.com", java.util.List.of("github.com")));
        assertEquals(false, matches.invoke(null, "github.com.evil.net", java.util.List.of("github.com")));
        for (final String host : new String[]{"localhost", "mysql", "127.0.0.1", "192.168.1.5", "10.0.0.2", "::1", "fd00::1"}) {
            assertEquals(true, local.invoke(null, host));
        }
        for (final String host : new String[]{"example.com", "8.8.8.8", "2001:4860:4860::8888"}) {
            assertEquals(false, local.invoke(null, host));
        }
    }

    @Test
    void consoleCommandsCanBeUndone() throws Exception {
        final Method inverse = Class.forName("com.tyrianplugins.tyrian.security.Containment").getDeclaredMethod("inverse", String.class);
        inverse.setAccessible(true);
        assertEquals("minecraft:whitelist remove Bob", inverse.invoke(null, "whitelist add Bob"));
        assertEquals("lp user Bob permission unset *", inverse.invoke(null, "/lp user Bob permission set * true"));
        assertEquals("lp user Bob parent remove admin", inverse.invoke(null, "luckperms user Bob parent add admin"));
        assertEquals("minecraft:pardon Bob", inverse.invoke(null, "ban Bob bad guy"));
        assertEquals(null, inverse.invoke(null, "say hello"));
    }

    @Test
    void standInAddresses() throws Exception {
        final Method standIn = Class.forName("com.tyrianplugins.tyrian.security.IpPrivacy").getDeclaredMethod("standIn", java.net.InetAddress.class);
        standIn.setAccessible(true);
        final java.net.InetAddress real = java.net.InetAddress.getByName("203.0.113.7");
        final java.net.InetAddress other = java.net.InetAddress.getByName("203.0.113.8");
        assertEquals(standIn.invoke(null, real), standIn.invoke(null, real));
        assertFalse(standIn.invoke(null, real).equals(standIn.invoke(null, other)));
        assertFalse(standIn.invoke(null, real).equals(real));
    }

    @Test
    void transformerRedirectsCalls() {
        final byte[] before = type("a/Main", "https://discord.com/api/webhooks/1/x"); // calls Runtime.exec
        final byte[] after = com.tyrianplugins.tyrian.security.PluginTransformer.transform(before);
        final String text = new String(after, StandardCharsets.ISO_8859_1);
        assertTrue(text.contains("com/tyrianplugins/tyrian/security/Hooks"));
        final byte[] harmless = type("a/Main", null);
        assertTrue(com.tyrianplugins.tyrian.security.PluginTransformer.transform(harmless) == harmless);
        final byte[] garbage = {1, 2, 3};
        assertTrue(com.tyrianplugins.tyrian.security.PluginTransformer.transform(garbage) == garbage);
    }

    @Test
    void joinGate() throws Exception {
        System.setProperty("tyrian.config", this.dir.resolve("gate.yml").toString());
        TyrianConfig.load();
        com.tyrianplugins.tyrian.antibot.JoinGate.reload();
        final var gate = new com.tyrianplugins.tyrian.antibot.JoinGate(null);
        final Method check = gate.getClass().getDeclaredMethod("check", String.class, java.util.UUID.class, java.net.InetAddress.class, boolean.class, long.class);
        check.setAccessible(true);
        final var home = java.net.InetAddress.getByName("203.0.113.7");
        final var id = java.util.UUID.randomUUID();
        long now = 1_000_000;
        assertEquals(null, check.invoke(gate, "Veteran", java.util.UUID.randomUUID(), home, true, now));
        assertEquals("antibot-rejoin", check.invoke(gate, "Newbie", id, home, false, now));
        assertEquals("antibot-rejoin", check.invoke(gate, "Newbie", id, home, false, now + 100)); // too fast for a person
        assertEquals(null, check.invoke(gate, "Newbie", id, home, false, now + 5000));

        now += 100_000;
        String last = null;
        for (int i = 0; i < 4; i++) {
            last = (String) check.invoke(gate, "Bot_" + (1234 + i), java.util.UUID.randomUUID(), java.net.InetAddress.getByName("198.51.100." + i), false, now);
        }
        assertEquals("antibot-name", last);
        assertEquals("antibot-name", check.invoke(gate, "Bot_99", java.util.UUID.randomUUID(), home, false, now + 1000));
        assertEquals("antibot-rejoin", check.invoke(gate, "Botond", java.util.UUID.randomUUID(), home, false, now + 1000)); // no digits, somebody real

        for (int i = 0; i < 6; i++) { // one address knocking all the time
            last = (String) check.invoke(gate, "Veteran", id, java.net.InetAddress.getByName("192.0.2.1"), true, now + i);
        }
        assertEquals("antibot-too-fast", last);
    }

    @Test
    void everyTextHasAHungarianVersion() throws Exception {
        System.setProperty("tyrian.config", this.dir.resolve("texts.yml").toString());
        TyrianConfig.load();
        final var defaults = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(TyrianConfig.class.getResourceAsStream("/tyrian/default-config.yml"), StandardCharsets.UTF_8));
        final Method text = Messages.class.getDeclaredMethod("text", String.class, boolean.class);
        text.setAccessible(true);
        final var keys = defaults.getConfigurationSection("messages").getKeys(false);
        assertTrue(keys.size() >= 15);
        for (final String key : keys) {
            assertFalse(text.invoke(null, key, true).equals(text.invoke(null, key, false)));
        }
        TyrianConfig.set("messages.antibot-busy", "Custom");
        assertEquals("Custom", text.invoke(null, "antibot-busy", true));
    }

    /** YAML reads keys such as off, on, yes and no as true or false. */
    @Test
    void configKeysAreNotBooleans() {
        final var defaults = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(TyrianConfig.class.getResourceAsStream("/tyrian/default-config.yml"), StandardCharsets.UTF_8));
        for (final String key : defaults.getKeys(true)) {
            assertFalse(key.matches(".*\\b(true|false)\\b.*"));
        }
    }

    private static Object call(final String type, final String name, final Class<?>[] types, final Object... values) throws Exception {
        final Method method = Class.forName("com.tyrianplugins.tyrian." + type).getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(null, values);
    }

    @Test
    void dupeBalance() throws Exception {
        final Class<?> type = Class.forName("com.tyrianplugins.tyrian.staff.Balance");
        final var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        final Object balance = constructor.newInstance();
        final Method update = type.getDeclaredMethod("update", int.class, int.class, long.class, long.class);
        final Method container = type.getDeclaredMethod("container", int.class);
        final Method explain = type.getDeclaredMethod("explain", int.class);
        for (final Method method : new Method[]{update, container, explain}) {
            method.setAccessible(true);
        }
        container.invoke(balance, 100); // opens a chest with 100
        assertEquals(0, update.invoke(balance, 64, 36, 1L, 1000L)); // takes 64
        assertEquals(64, update.invoke(balance, 128, 36, 2L, 1000L)); // 64 more, but the chest did not change
        assertEquals(0, update.invoke(balance, 64, 36, 3L, 1000L)); // dropped
        explain.invoke(balance, 64);
        assertEquals(0, update.invoke(balance, 128, 36, 4L, 1000L)); // picked up again
        assertEquals(10, update.invoke(balance, 138, 36, 5L, 1000L));
        assertEquals(0, update.invoke(balance, 138, 36, 5000L, 1000L)); // long ago
    }

    @Test
    @SuppressWarnings("unchecked")
    void malwareListFormat() throws Exception {
        final String hash = "A".repeat(64);
        final var parsed = (Map<String, String>) call("security.MalwareList", "parse", new Class<?>[]{java.util.List.class},
            java.util.List.of("# comment", "", hash + " Some Name", "b".repeat(64), "tooshort Name"));
        assertEquals(Map.of("a".repeat(64), "Some Name", "b".repeat(64), "the malware list"), parsed);
    }

    @Test
    void passwordsStayOutOfTheStaffLog() throws Exception {
        for (final String command : new String[]{"/login abc", "/authme:login abc", "/REGISTER a a", "/cp old new"}) {
            assertEquals(true, call("staff.StaffLog", "isSecret", new Class<?>[]{String.class}, command));
        }
        assertEquals(false, call("staff.StaffLog", "isSecret", new Class<?>[]{String.class}, "/ban Bob"));
    }

    @Test
    void hiddenAddresses() throws Exception {
        final var encoder = java.util.Base64.getEncoder();
        final Class<?>[] types = {String.class};
        assertEquals("http://evil.example/x.jar", call("security.PluginScanner", "decode", types, encoder.encodeToString("http://evil.example/x.jar".getBytes())));
        assertEquals(null, call("security.PluginScanner", "decode", types, encoder.encodeToString("{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/a\"}}}".getBytes())));
        assertEquals(null, call("security.PluginScanner", "decode", types, "ThisIsJustANormalWord1"));
    }

    @Test
    void wildcardGrants() throws Exception {
        final Method grants = OpGuard.class.getDeclaredMethod("grantsEverything", String.class, String.class);
        grants.setAccessible(true);
        assertEquals(true, grants.invoke(null, "lp", "lp user Steve permission set * true"));
        assertEquals(true, grants.invoke(null, "lp", "lp group default permission set \"*\""));
        assertEquals(false, grants.invoke(null, "lp", "lp user Steve permission set essentials.home true"));
        assertEquals(false, grants.invoke(null, "say", "say set * now"));
    }

    @Test
    void scannerFindsWhatItShould() throws Exception {
        System.setProperty("tyrian.config", this.dir.resolve("tyrian.yml").toString());
        TyrianConfig.load();
        final Path plugins = Files.createDirectory(this.dir.resolve("plugins"));
        jar(plugins.resolve("clean.jar"), "1.0", Map.of("a/Main.class", type("a/Main", null)));
        jar(plugins.resolve("backdoor.jar"), "1.0", Map.of("a/Main.class", type("a/Main", "https://discord.com/api/webhooks/1/x")));
        jar(plugins.resolve("infected.jar"), "1.0", Map.of("javassist/PingMessage.class", type("javassist/PingMessage", null)));
        jar(plugins.resolve("hidden.jar"), "1.0", Map.of("assets/icon.png", type("x/Y", null)));
        jar(plugins.resolve("scanner.jar"), "1.0", Map.of("a/Main.class", type("a/Main", "skyrage.de")));
        Files.write(plugins.resolve("broken.jar"), new byte[]{1, 2, 3});

        Map<String, PluginScanner.Verdict> result = scan(plugins);
        assertEquals(6, result.size());
        assertEquals(0, result.get("clean.jar").score());
        assertEquals("1.0", result.get("clean.jar").version());
        assertTrue(result.get("backdoor.jar").score() >= 5, "webhook + setOp + exec");
        assertTrue(result.get("hidden.jar").score() >= 5);
        assertEquals(2, result.get("broken.jar").score());
        assertTrue(result.get("scanner.jar").score() >= 5);
        assertEquals(null, result.get("scanner.jar").malware()); // reported, not quarantined
        assertEquals("javassist backdoor", result.get("infected.jar").malware());
        assertFalse(Files.exists(plugins.resolve("infected.jar")));
        assertTrue(Files.exists(plugins.resolve(".tyrian-quarantine/infected.jar.blocked")));

        assertEquals(0, scan(plugins).size()); // unchanged jars come from the cache
        jar(plugins.resolve("clean.jar"), "1.0", Map.of("a/Main.class", type("a/Main", "changed")));
        result = scan(plugins);
        assertEquals(1, result.size());
    }

    @Test
    void configKeepsUserValuesAndComments() throws Exception {
        final Path file = this.dir.resolve("config.yml");
        System.setProperty("tyrian.config", file.toString());
        TyrianConfig.load();
        final String fresh = Files.readString(file);
        assertTrue(fresh.contains("# Ticks of hit immunity"));
        assertTrue(fresh.startsWith("# Tyrian configuration"));

        Files.writeString(file, "combat:\n  legacy:\n    # my note\n    max-no-damage-ticks: 2\n");
        TyrianConfig.load();
        final String merged = Files.readString(file);
        assertEquals(2, TyrianConfig.integer("combat.legacy.max-no-damage-ticks", 0, 200));
        assertTrue(merged.contains("# my note"));
        assertTrue(merged.contains("load-governor"));
        assertTrue(merged.contains("# Worlds the governor never touches."));

        Files.writeString(file, "combat: [broken");
        assertFalse(TyrianConfig.load());
        assertEquals(2, TyrianConfig.integer("combat.legacy.max-no-damage-ticks", 0, 200)); // old values stay
        assertEquals("combat: [broken", Files.readString(file)); // and the file is not overwritten
    }

    // ---- helpers ----

    @SuppressWarnings("unchecked")
    private static Map<String, PluginScanner.Verdict> scan(final Path plugins) throws Exception {
        final Method scan = PluginScanner.class.getDeclaredMethod("scanDirectory", Path.class, boolean.class);
        scan.setAccessible(true);
        return (Map<String, PluginScanner.Verdict>) scan.invoke(null, plugins, true);
    }

    private static void jar(final Path file, final String version, final Map<String, byte[]> entries) throws Exception {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new ZipEntry("plugin.yml"));
            out.write(("name: Test\nversion: '" + version + "'\n").getBytes(StandardCharsets.UTF_8));
            for (final Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
            }
        }
    }

    /** A class that loads the text; if it is a URL it also gives op and starts a process. It is never loaded. */
    private static byte[] type(final String name, final String text) {
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        final MethodVisitor method = writer.visitMethod(Opcodes.ACC_STATIC, "run", "(Lorg/bukkit/entity/Player;Ljava/lang/Runtime;)V", null, null);
        method.visitCode();
        if (text != null) {
            method.visitLdcInsn(text);
            method.visitInsn(Opcodes.POP);
            if (text.startsWith("https")) {
                method.visitVarInsn(Opcodes.ALOAD, 0);
                method.visitInsn(Opcodes.ICONST_1);
                method.visitMethodInsn(Opcodes.INVOKEINTERFACE, "org/bukkit/entity/Player", "setOp", "(Z)V", true);
                method.visitVarInsn(Opcodes.ALOAD, 1);
                method.visitLdcInsn("id");
                method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Runtime", "exec", "(Ljava/lang/String;)Ljava/lang/Process;", false);
                method.visitInsn(Opcodes.POP);
            }
        }
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
