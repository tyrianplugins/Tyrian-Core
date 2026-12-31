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

    // ---- BuDly ----

    private static Object make(final String type) throws Exception {
        final var constructor = Class.forName("com.tyrianplugins.tyrian." + type).getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static Method method(final Object target, final String name) {
        for (final Method method : target.getClass().getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new AssertionError(name);
    }

    /** Clicks at these moments (milliseconds) and returns how often a machine was suspected. */
    private static int suspected(final java.util.function.DoubleSupplier interval, final int clicks) throws Exception {
        final Object detector = make("budly.Clicks");
        final Method tick = method(detector, "tick");
        double next = 1000;
        int done = 0;
        int suspected = 0;
        for (int now = 0; done < clicks; now += 50) {
            int count = 0;
            while (next < now + 50) {
                count++;
                done++;
                next += Math.max(20, interval.getAsDouble());
            }
            if (!tick.invoke(detector, count, 25.0).toString().equals("FINE")) {
                suspected++;
            }
        }
        return suspected;
    }

    @Test
    void autoClickers() throws Exception {
        final java.util.Random random = new java.util.Random(5);
        for (final double interval : new double[]{50, 62.5, 71, 83.3, 100, 125, 150}) {
            assertTrue(suspected(() -> interval, 1000) > 0, "a click every " + interval + " ms");
            assertTrue(suspected(() -> interval + random.nextGaussian() * 2, 2000) > 0, "with a tiny jitter " + interval);
        }
        assertTrue(suspected(() -> 25, 200) > 0, "40 clicks per second");
    }

    @Test
    void peopleClickUnevenly() throws Exception {
        final java.util.Random random = new java.util.Random(7);
        int wrong = 0;
        for (int person = 0; person < 200; person++) {
            final double speed = 65 + random.nextDouble() * 100;
            final double uneven = 0.12 + random.nextDouble() * 0.15;
            final double[] mood = {0};
            wrong += suspected(() -> {
                mood[0] = mood[0] * 0.95 + random.nextGaussian() * 0.02;
                return speed * (1 + mood[0] + random.nextGaussian() * uneven);
            }, 3000) > 0 ? 1 : 0;
        }
        assertEquals(0, wrong, "people of 200 who click for minutes");
    }

    @Test
    void gameClock() throws Exception {
        final Object normal = make("budly.GameClock");
        final Object fast = make("budly.GameClock");
        final Method tick = method(normal, "tick");
        int caught = 0;
        long time = 1_000_000_000L;
        for (int i = 0; i < 2000; i++) {
            // Every 200 ticks the connection hangs for 2 seconds, then everything arrives at once.
            final long arrival = time + i * 50_000_000L;
            final long hung = i % 200 < 40 ? time + (i / 200 * 200 + 40) * 50_000_000L : arrival;
            assertEquals(false, tick.invoke(normal, hung));
            caught += (boolean) tick.invoke(fast, time + i * 45_000_000L) ? 1 : 0;
        }
        assertTrue(caught >= 5, "ten percent too fast: " + caught);
    }

    private static final class Mover {
        private final Object motion;
        private final Method tick;
        private final Class<?> around = Class.forName("com.tyrianplugins.tyrian.budly.Motion$Surroundings");
        private final Object limits;
        private final java.util.List<String> found = new java.util.ArrayList<>();

        private Mover() throws Exception {
            this.motion = make("budly.Motion");
            this.tick = method(this.motion, "tick");
            final var constructor = Class.forName("com.tyrianplugins.tyrian.budly.Motion$Limits").getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            this.limits = constructor.newInstance(0.08, 0.42, 0.6, 0.13, 1);
        }

        private void move(final double horizontal, final double dy, final boolean ground, final boolean air) throws Exception {
            final var constructor = this.around.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            final String result = this.tick.invoke(this.motion, horizontal, dy, ground, constructor.newInstance(air, false, false), this.limits).toString();
            if (!result.equals("FINE")) {
                this.found.add(result);
            }
        }
    }

    @Test
    void movement() throws Exception {
        final Mover honest = new Mover();
        for (int jump = 0; jump < 50; jump++) { // sprint jumping
            double speed = 0.42;
            double height = 0;
            for (int i = 0; i < 12; i++) {
                final double dy = Math.max(speed, -height);
                height += dy;
                honest.move(i == 0 ? 0.5 : 0.36 - i * 0.004, dy, height == 0, height > 0.7);
                speed = (speed - 0.08) * 0.98;
            }
        }
        double fall = 0; // a long fall
        for (int i = 0; i < 100; i++) {
            honest.move(0.1, fall, false, true);
            fall = (fall - 0.08) * 0.98;
        }
        assertEquals(java.util.List.of(), honest.found);

        final Mover hovering = new Mover();
        final Mover gliding = new Mover();
        final Mover fast = new Mover();
        final Mover spoofing = new Mover();
        final Mover jumping = new Mover();
        double speed = 0;
        for (int i = 0; i < 40; i++) {
            hovering.move(0.2, 0, false, true);
            gliding.move(0.2, -0.05, false, true);
            fast.move(0.6, 0, true, false);
            spoofing.move(0.1, speed, true, true);
            speed = (speed - 0.08) * 0.98;
        }
        jumping.move(0, 0, true, false);
        jumping.move(0, 0.9, false, true);
        assertTrue(hovering.found.contains("FLY"), "hover");
        assertTrue(gliding.found.contains("FLY"), "slow fall");
        assertTrue(fast.found.contains("SPEED"), "speed");
        assertTrue(spoofing.found.contains("NO_FALL"), "no fall");
        assertTrue(jumping.found.contains("HIGH_JUMP"), "high jump");
    }

    @Test
    void aim() throws Exception {
        final Class<?> d = double.class;
        final Class<?>[] distance = {d, d, d, d, d, d, d, d};
        assertEquals(2.7, (double) call("budly.Aim", "distance", distance, 0.0, 1.62, 0.0, 0.0, 0.0, 3.0, 0.6, 1.8), 1e-9);
        final Class<?>[] angle = {d, d, d, float.class, float.class, d, d, d, d, d};
        assertTrue((double) call("budly.Aim", "angle", angle, 0.0, 1.62, 0.0, 0f, 0f, 0.0, 0.0, 3.0, 0.6, 1.8) <= 0, "looks at it (south)");
        assertTrue((double) call("budly.Aim", "angle", angle, 0.0, 1.62, 0.0, -90f, 0f, 3.0, 0.0, 0.0, 0.6, 1.8) <= 0, "looks at it (east)");
        assertTrue((double) call("budly.Aim", "angle", angle, 0.0, 1.62, 0.0, 180f, 0f, 0.0, 0.0, 3.0, 0.6, 1.8) > 140, "looks away");
    }

    @Test
    void engineGroups() throws Exception {
        final Class<?>[] text = {String.class};
        for (final String[] pair : new String[][]{{"Simulation", "MOVEMENT"}, {"TimerLimit", "MOVEMENT"}, {"Phase", "MOVEMENT"}, {"AntiKB", "KNOCKBACK"}, {"AntiExplosion", "KNOCKBACK"},
            {"Reach", "REACH"}, {"Hitboxes", "HITBOX"}, {"FastBreak", "BUILDING"}, {"RotationPlace", "BUILDING"}, {"BadPacketsA", "PACKETS"}, {"Post", "PACKETS"}, {"NoSlow", "ACTIONS"}, {"SprintB", "ACTIONS"}}) {
            assertEquals(pair[1], call("budly.BuDly$Check", "ofEngine", text, pair[0]).toString());
        }
    }

    private static java.nio.FloatBuffer floats(final String name) throws Exception {
        try (var in = TyrianTestSuite.class.getResourceAsStream("/tyrian/" + name)) {
            return java.nio.ByteBuffer.wrap(in.readAllBytes()).asFloatBuffer();
        }
    }

    private static float[][] rows(final java.nio.FloatBuffer data, final int rows, final int columns) {
        final float[][] result = new float[rows][columns];
        for (final float[] row : result) {
            data.get(row);
        }
        return result;
    }

    /** The server has to calculate the same as the training did, otherwise the network judges nonsense. */
    @Test
    void networkMatchesTheTraining() throws Exception {
        final Object brain = call("budly.Brain", "load", new Class<?>[0]);
        final Method judge = method(brain, "judge");
        final var data = floats("budly-aim-test.bin");
        final float[][][] windows = {rows(data, 7, 40), rows(data, 7, 40), rows(data, 7, 40), rows(data, 7, 40)};
        for (final float[][] window : windows) {
            final float expected = data.get();
            assertEquals(expected, (float) judge.invoke(brain, (Object) window), 0.01, "expected " + expected);
        }

        final var fight = floats("budly-window-test.bin");
        final float[][] raw = rows(fight, 5, 41); // yaw, pitch and the opponent relative to the player
        final float[][] wanted = rows(fight, 7, 40);
        final float[][] ticks = new float[5][41];
        for (int i = 0; i < 41; i++) {
            final double flat = Math.hypot(raw[2][i], raw[4][i]);
            final double height = raw[3][i] + 0.9 - 1.62;
            ticks[0][i] = raw[0][i];
            ticks[1][i] = raw[1][i];
            ticks[2][i] = (float) Math.toDegrees(Math.atan2(-raw[2][i], raw[4][i]));
            ticks[3][i] = (float) -Math.toDegrees(Math.atan2(height, flat));
            ticks[4][i] = (float) Math.sqrt(flat * flat + height * height);
        }
        final float[][] window = (float[][]) call("budly.Duel", "window", new Class<?>[]{float[][].class}, (Object) ticks);
        for (int row = 0; row < 7; row++) {
            for (int i = 0; i < 40; i++) {
                assertEquals(wanted[row][i], window[row][i], 0.002, "row " + row + " tick " + i);
            }
        }
    }

    // ---- antibot ----

    @Test
    void arc() throws Exception {
        final var constructor = Class.forName("com.tyrianplugins.tyrian.antibot.Arc").getDeclaredConstructor(double.class);
        constructor.setAccessible(true);
        for (double push = 0.22; push < 0.36; push += 0.01) {
            assertTrue(answers(constructor.newInstance(push), push), "a real client, push " + push);
            assertEquals(false, answers(constructor.newInstance(push), push > 0.29 ? push - 0.05 : push + 0.05), "a recorded answer to another push");
        }
    }

    /** Only movements of more than a sixteenth of a block are reported, as on the server. */
    private static boolean answers(final Object arc, final double push) throws Exception {
        final Method move = method(arc, "move");
        double speed = push;
        double height = 0;
        double reported = 0;
        boolean passed = false;
        for (int i = 0; i < 12; i++) {
            height = Math.max(0, height + speed);
            speed = (speed - 0.08) * 0.98;
            if (Math.abs(height - reported) > 0.0625) {
                passed |= (boolean) move.invoke(arc, reported, height);
                reported = height;
            }
        }
        return passed;
    }

    @Test
    void linksAndRepeatedChat() throws Exception {
        for (final String text : new String[]{"join https://x.example", "discord.gg/abc", "play.server.net now", "1.2.3.4", "best server (dot) com"}) {
            assertEquals(true, call("antibot.SpamGuard", "isLink", new Class<?>[]{String.class}, text), text);
        }
        for (final String text : new String[]{"hello everyone", "i have 3.5 diamonds", "ok...then", "version 1.21.11?"}) {
            assertEquals(false, call("antibot.SpamGuard", "isLink", new Class<?>[]{String.class}, text), text);
        }
        final Object guard = make("antibot.SpamGuard");
        final Method together = method(guard, "together");
        assertEquals(false, together.invoke(guard, new java.util.UUID(1, 1), "Buy cheap ranks here 12", 0L));
        assertEquals(false, together.invoke(guard, new java.util.UUID(1, 1), "Buy cheap ranks here 13", 1L));
        assertEquals(false, together.invoke(guard, new java.util.UUID(1, 2), "buy cheap ranks here!", 2L));
        assertEquals(true, together.invoke(guard, new java.util.UUID(1, 3), "Buy cheap ranks here 99", 3L));
        assertEquals(false, together.invoke(guard, new java.util.UUID(1, 4), "Buy cheap ranks here", 100_000L));
    }

    // ---- backups ----

    @Test
    void backups() throws Exception {
        final java.nio.file.Path base = this.dir;
        final var constructor = Class.forName("com.tyrianplugins.tyrian.backup.Snapshots").getDeclaredConstructor(java.nio.file.Path.class);
        constructor.setAccessible(true);
        final java.nio.file.Path root = base.resolve("tyrian-backups");
        final Object snapshots = constructor.newInstance(root);
        final Method create = method(snapshots, "create");
        final Method names = method(snapshots, "names");
        final var region = java.nio.file.Files.createDirectories(base.resolve("world/region")).resolve("r.0.0.mca");
        final var level = base.resolve("world/level.dat");
        java.nio.file.Files.writeString(region, "old chunks");
        java.nio.file.Files.writeString(level, "same");
        java.nio.file.Files.writeString(base.resolve("world/session.lock"), "x");
        create.invoke(snapshots, base, java.util.List.of("world"), 0L);
        final String first = (String) ((java.util.List<?>) names.invoke(snapshots)).getFirst();
        Thread.sleep(1100);
        java.nio.file.Files.writeString(region, "new chunks, more of them");
        final Object result = create.invoke(snapshots, base, java.util.List.of("world"), 0L);
        assertEquals(1, method(result, "copied").invoke(result), "only the changed file is copied");
        assertEquals("old chunks", java.nio.file.Files.readString(root.resolve(first).resolve("world/region/r.0.0.mca")), "the older backup stays as it was");
        assertEquals(2, ((java.util.List<?>) names.invoke(snapshots)).size());

        java.nio.file.Files.writeString(base.resolve("world/broken.txt"), "griefed");
        final var aside = (java.nio.file.Path) method(snapshots, "restore").invoke(snapshots, base, first);
        assertEquals("old chunks", java.nio.file.Files.readString(region));
        assertTrue(java.nio.file.Files.notExists(base.resolve("world/broken.txt")));
        assertTrue(java.nio.file.Files.exists(aside.resolve("world/broken.txt")), "nothing is lost");
        java.nio.file.Files.writeString(region, "changed after the restore"); // must not change the backup
        assertEquals("old chunks", java.nio.file.Files.readString(root.resolve(first).resolve("world/region/r.0.0.mca")));

        assertEquals(1, method(snapshots, "prune").invoke(snapshots, 1));
        assertTrue(java.nio.file.Files.notExists(root.resolve(first)));
        assertEquals(1, ((java.util.List<?>) names.invoke(snapshots)).size());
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
