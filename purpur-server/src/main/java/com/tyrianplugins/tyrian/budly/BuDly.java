package com.tyrianplugins.tyrian.budly;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.Messages;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import com.tyrianplugins.tyrian.security.Alerts;
import io.netty.channel.Channel;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.slf4j.Logger;

/** BuDly, a small anticheat. When in doubt it stays silent: a missed cheater is better than an accused honest player. */
public final class BuDly implements Listener, Runnable {

    public enum Check {
        // Simple checks. The first five only run without the engine, which is far more exact.
        FLY(3), SPEED(3), HIGH_JUMP(3), NO_FALL(2), TIMER(3), AUTO_CLICKER(2), AIM(3), MULTI_HIT(2), NO_SWING(4),
        // Reach comes from the engine if it runs, otherwise from the simple check.
        REACH(3),
        // Engine. One tick of impossible movement is one failure, so that number is high.
        MOVEMENT(100), KNOCKBACK(5), HITBOX(5), BUILDING(10), PACKETS(20), ACTIONS(10),
        // The neural network. It needs at least 16 seconds of fighting for one failure.
        AI_AIM(1);

        /** Times it has to fail before staff hear of it. */
        private final int alertAt;
        private boolean enabled;

        Check(final int alertAt) {
            this.alertAt = alertAt;
        }

        public String key() {
            return this.name().toLowerCase(Locale.ROOT).replace('_', '-');
        }

        private boolean replacedByEngine() {
            return this.ordinal() <= TIMER.ordinal();
        }

        /** The engine has about 150 checks. This is the group that one of them belongs to. */
        static Check ofEngine(final String name) {
            final String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals("reach")) {
                return REACH;
            } else if (lower.equals("hitboxes")) {
                return HITBOX;
            } else if (lower.startsWith("antikb") || lower.startsWith("antiexplosion") || lower.startsWith("knockback") || lower.startsWith("explosion")) {
                return KNOCKBACK;
            } else if (lower.contains("place") || lower.contains("break") || lower.contains("baritone") || lower.contains("scaffold")) {
                return BUILDING;
            } else if (lower.startsWith("badpackets") || lower.startsWith("packetorder") || lower.startsWith("crash") || lower.equals("post") || lower.startsWith("transaction") || lower.startsWith("exploit") || lower.startsWith("chat")) {
                return PACKETS;
            } else if (lower.equals("simulation") || lower.contains("groundspoof") || lower.contains("timer") || lower.equals("nofall") || lower.startsWith("flight") || lower.equals("phase")) {
                return MOVEMENT;
            }
            return ACTIONS;
        }

        /** Slow checks forget one failure in 30 seconds. The group is empty again after five minutes at the latest. */
        private double forgetPerSecond() {
            return Math.max(FORGET_PER_SECOND, this.alertAt / 300.0);
        }
    }

    private record Spot(double x, double y, double z) {
    }

    /** A hit whose aim is judged a moment later, because players turn and hit in the same tick. */
    private record Hit(int due, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, List<Spot> target, double width, double height) {
    }

    private static final class Watch {
        private final Player player;
        private final PacketTap tap = new PacketTap();
        private final Clicks clicks = new Clicks();
        private final GameClock clock = new GameClock();
        private final Motion motion = new Motion();
        private final Deque<Spot> history = new ArrayDeque<>();
        private final Deque<float[]> views = new ArrayDeque<>();
        private final Deque<Hit> hits = new ArrayDeque<>();
        private final Map<Check, Double> failed = new EnumMap<>(Check.class);
        private final Map<Check, Integer> alerted = new EnumMap<>(Check.class);
        private double x = Double.NaN;
        private double y;
        private double z;
        private int framesThisSecond;
        private boolean steady;
        private Location safe;
        private int noHitsUntil;
        private final Duel duel = brain == null ? null : new Duel(brain);
        private Player opponent;
        private int opponentUntil;

        private Watch(final Player player) {
            this.player = player;
            this.motion.pause(60);
        }
    }

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path FILE = Path.of("logs", "tyrian-budly.log");
    private static final String HANDLER = "tyrian_budly";
    private static final int HISTORY = 40;
    /** One failure is forgotten every 30 seconds. */
    private static final double FORGET_PER_SECOND = 1 / 30.0;

    private static boolean enabled;
    private static String action = "alert";
    private static int kickAt;
    private static double maxClicks;
    private static boolean aiEnabled;
    /** Well above the 1.3 at which the training found all cheats, because an accusation is worse than a miss. */
    private static final double AI_LIMIT = 2.5;
    private static final Brain brain = loadBrain();

    private final Map<UUID, Watch> players = new HashMap<>();
    private final List<String> lines = new ArrayList<>();
    private int now;

    public static void reload() {
        action = TyrianConfig.mode("budly.action", List.of("alert", "stop", "kick"), "alert");
        enabled = TyrianConfig.bool("budly.enabled");
        kickAt = TyrianConfig.integer("budly.kick-at", 3, 1000);
        aiEnabled = TyrianConfig.bool("budly.ai");
        maxClicks = TyrianConfig.decimal("budly.max-clicks-per-second", 10, 100);
        for (final Check check : Check.values()) {
            check.enabled = TyrianConfig.bool("budly.checks." + check.key());
        }
    }

    private static Brain loadBrain() {
        try {
            return Brain.load();
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("The neural network of BuDly could not be loaded, everything else runs", ex);
            return null;
        }
    }

    public static String describe() {
        return enabled ? action + (Engine.active() ? ", engine on" : ", engine off") + (brain != null && aiEnabled ? ", AI on" : ", AI off") : "off";
    }

    // ---- players ----

    public void start() {
        Bukkit.getOnlinePlayers().forEach(this::watch);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(final PlayerJoinEvent event) {
        this.watch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(final PlayerQuitEvent event) {
        this.players.remove(event.getPlayer().getUniqueId());
    }

    private void watch(final Player player) {
        final UUID id = player.getUniqueId();
        if (id.getMostSignificantBits() == 0) {
            return; // Bedrock players of Floodgate move by other rules
        }
        final Watch watch = new Watch(player);
        this.players.put(id, watch);
        final Channel channel = ((CraftPlayer) player).getHandle().connection.connection.channel;
        channel.eventLoop().execute(() -> {
            if (channel.pipeline().get(HANDLER) != null) {
                channel.pipeline().remove(HANDLER); // after /reload
            }
            if (channel.pipeline().get("packet_handler") != null) {
                channel.pipeline().addBefore("packet_handler", HANDLER, watch.tap);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(final PlayerVelocityEvent event) {
        this.pause(event.getPlayer(), 40);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(final PlayerTeleportEvent event) {
        this.pause(event.getPlayer(), 20);
        final Watch watch = this.players.get(event.getPlayer().getUniqueId());
        if (watch != null) {
            watch.safe = null;
            watch.history.clear();
        }
    }

    private void pause(final Player player, final int ticks) {
        final Watch watch = this.players.get(player.getUniqueId());
        if (watch != null) {
            watch.motion.pause(ticks + pingTicks(player));
        }
    }

    private static int pingTicks(final Player player) {
        return Math.clamp(player.getPing() / 50, 0, 40);
    }

    // ---- every tick ----

    @Override
    public void run() {
        this.now++;
        final boolean normalSpeed = Bukkit.getServerTickManager().isRunningNormally() && Bukkit.getServerTickManager().getTickRate() == 20;
        for (Engine.Flag flag = Engine.poll(); flag != null; flag = Engine.poll()) {
            final Watch watch = this.players.get(flag.player());
            if (watch != null) {
                this.fail(watch, Check.ofEngine(flag.check()), weight(flag), flag.check() + (flag.details().isBlank() ? "" : " (" + flag.details().replaceAll(" /gl .*", "") + ")"));
            }
        }
        final Set<UUID> ignored = new HashSet<>();
        for (final Watch watch : List.copyOf(this.players.values())) {
            final Player player = watch.player;
            final Location location = player.getLocation();
            watch.history.addFirst(new Spot(location.getX(), location.getY(), location.getZ()));
            if (watch.history.size() > HISTORY) {
                watch.history.removeLast();
            }
            final boolean ignore = !enabled || !normalSpeed || player.hasPermission("tyrian.budly.bypass");
            if (ignore) {
                ignored.add(player.getUniqueId());
            }
            if (watch.tap.pushed) {
                watch.tap.pushed = false;
                watch.motion.pause(40 + pingTicks(player));
            }
            for (PacketTap.Frame frame = watch.tap.poll(); frame != null; frame = watch.tap.poll()) {
                if (ignore) {
                    watch.motion.pause(20);
                    watch.clock.reset();
                } else {
                    this.frame(watch, frame);
                }
            }
            while (!watch.hits.isEmpty() && watch.hits.peekFirst().due <= this.now) {
                this.aim(watch, watch.hits.removeFirst());
            }
            if (this.now % 20 == 0) {
                watch.steady = watch.framesThisSecond >= 18 && watch.framesThisSecond <= 22;
                watch.framesThisSecond = 0;
                watch.failed.replaceAll((check, times) -> Math.max(0, times - check.forgetPerSecond()));
                watch.alerted.entrySet().removeIf(entry -> watch.failed.getOrDefault(entry.getKey(), 0.0) < 0.5);
            }
        }
        Engine.update(action.equals("alert"), ignored);
        if (this.now % 100 == 0) {
            this.flush(false);
        }
    }

    private void frame(final Watch watch, final PacketTap.Frame frame) {
        final Player player = watch.player;
        watch.framesThisSecond++;
        // One entry per tick, so that an old view does not excuse a hit much later.
        final float[] view = frame.turned ? new float[]{frame.yaw, frame.pitch} : watch.views.peekFirst();
        if (view != null) {
            watch.views.addFirst(view);
            if (watch.views.size() > 6) {
                watch.views.removeLast();
            }
        }
        if (frame.exact) {
            if (watch.clock.tick(frame.time)) {
                this.fail(watch, Check.TIMER, "the game runs too fast");
            }
            switch (watch.clicks.tick(frame.busy ? 0 : frame.swings, maxClicks)) {
                case TOO_FAST -> this.fail(watch, Check.AUTO_CLICKER, "more than " + Math.round(maxClicks) + " clicks per second");
                case TOO_REGULAR -> this.fail(watch, Check.AUTO_CLICKER, String.format(Locale.ROOT, "%.1f clicks per second, as regular as a machine", watch.clicks.rate()));
                case FINE -> {
                }
            }
            if (watch.steady && !frame.attacks.isEmpty()) {
                if (new HashSet<>(frame.attacks).size() > 1) {
                    this.fail(watch, Check.MULTI_HIT, "hit several targets at the same moment");
                }
                if (frame.swings == 0) {
                    this.fail(watch, Check.NO_SWING, "hit without moving the arm");
                }
            }
        }

        this.duel(watch, frame);

        final double dx = frame.moved ? frame.x - watch.x : 0;
        final double dy = frame.moved ? frame.y - watch.y : 0;
        final double dz = frame.moved ? frame.z - watch.z : 0;
        final boolean first = Double.isNaN(watch.x);
        if (frame.moved) {
            watch.x = frame.x;
            watch.y = frame.y;
            watch.z = frame.z;
        }
        if (frame.teleported || first) {
            watch.motion.pause(20);
            return;
        }
        if (!frame.exact && !frame.moved) {
            return;
        }
        if (cannotJudge(player) || !Double.isFinite(watch.x + watch.y + watch.z) || Math.abs(watch.x) > 3.1e7 || Math.abs(watch.z) > 3.1e7) {
            watch.motion.pause(40);
            return;
        }
        final Motion.Surroundings around = surroundings(player.getWorld(), watch.x, watch.y, watch.z, player.getHeight());
        final int ping = pingTicks(player);
        final Motion.Limits limits = new Motion.Limits(value(player, Attribute.GRAVITY, 0.08), value(player, Attribute.JUMP_STRENGTH, 0.42) + jumpBoost(player),
            value(player, Attribute.STEP_HEIGHT, 0.6), value(player, Attribute.MOVEMENT_SPEED, 0.1), ping);
        final Motion.Result result = watch.motion.tick(Math.hypot(dx, dz), dy, frame.ground, around, limits);
        if (result == Motion.Result.FINE) {
            if (!around.air() && !watch.motion.paused() && this.now % 10 == 0 && player.isOnGround()) {
                watch.safe = player.getLocation();
            }
            return;
        }
        if (standsOnEntity(player) || !player.isChunkSent(player.getLocation().getChunk())) {
            watch.motion.pause(20);
            return;
        }
        switch (result) {
            case FLY -> this.fail(watch, Check.FLY, "stays in the air");
            case HIGH_JUMP -> this.fail(watch, Check.HIGH_JUMP, String.format(Locale.ROOT, "went up %.2f blocks in one tick", dy));
            case SPEED -> this.fail(watch, Check.SPEED, "moves faster than possible");
            case NO_FALL -> this.fail(watch, Check.NO_FALL, "claims to stand on the ground in the air");
            default -> {
            }
        }
    }

    /** Feeds the neural network while the player fights somebody. */
    private void duel(final Watch watch, final PacketTap.Frame frame) {
        if (watch.duel == null || !aiEnabled) {
            return;
        }
        final Player player = watch.player;
        final Player opponent = watch.opponent;
        final float[] view = watch.views.peekFirst();
        if (opponent == null || this.now > watch.opponentUntil || !opponent.isOnline() || opponent.getWorld() != player.getWorld() || view == null || Double.isNaN(watch.x)
            || frame.teleported || player.isInsideVehicle() || opponent.isInsideVehicle() || player.isGliding() || player.getPing() > 400) {
            watch.duel.interrupt();
            return;
        }
        final Location there = opponent.getLocation();
        final double x = frame.moved ? frame.x : watch.x;
        final double y = frame.moved ? frame.y : watch.y;
        final double z = frame.moved ? frame.z : watch.z;
        if (watch.duel.tick(view[0], view[1], there.getX() - x, there.getY() - y, there.getZ() - z, System.currentTimeMillis()) && watch.duel.score() > AI_LIMIT) {
            watch.duel.restart();
            this.fail(watch, Check.AI_AIM, String.format(Locale.ROOT, "aims like a cheat (AI score %.1f, limit %.1f)", watch.duel.score(), AI_LIMIT));
        }
    }

    private static boolean cannotJudge(final Player player) {
        return player.getAllowFlight() || player.isFlying() || player.isInsideVehicle() || player.isGliding() || player.isRiptiding() || player.isDead() || player.isSleeping()
            || player.getGameMode() == GameMode.SPECTATOR || player.hasPotionEffect(PotionEffectType.LEVITATION) || player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
            || player.hasPotionEffect(PotionEffectType.DOLPHINS_GRACE);
    }

    private static double value(final Player player, final Attribute attribute, final double fallback) {
        final AttributeInstance instance = player.getAttribute(attribute);
        return instance == null ? fallback : instance.getValue();
    }

    private static double jumpBoost(final Player player) {
        final var effect = player.getPotionEffect(PotionEffectType.JUMP_BOOST);
        return effect == null ? 0 : 0.1 * (effect.getAmplifier() + 1);
    }

    private static Motion.Surroundings surroundings(final World world, final double x, final double y, final double z, final double height) {
        final int minX = floor(x - 0.4);
        final int maxX = floor(x + 0.4);
        final int minZ = floor(z - 0.4);
        final int maxZ = floor(z + 0.4);
        // Fences and walls are one and a half blocks high, so look a little deeper than the feet.
        final int minY = floor(y - 0.6);
        final int maxY = floor(y + height + 0.1);
        boolean air = true;
        boolean special = false;
        for (int blockX = minX; blockX <= maxX; blockX++) {
            for (int blockZ = minZ; blockZ <= maxZ; blockZ++) {
                if (!world.isChunkLoaded(blockX >> 4, blockZ >> 4)) {
                    return new Motion.Surroundings(false, true, false);
                }
                for (int blockY = minY; blockY <= maxY; blockY++) {
                    final Material type = world.getType(blockX, blockY, blockZ);
                    if (!type.isAir()) {
                        air = false;
                        special |= special(type);
                    }
                }
            }
        }
        final int blockX = floor(x);
        final int blockZ = floor(z);
        special |= special(world.getType(blockX, floor(y - 1.1), blockZ)) || special(world.getType(blockX, floor(y - 2.1), blockZ));
        final boolean lowCeiling = !world.getType(blockX, floor(y + height + 0.6), blockZ).isAir();
        return new Motion.Surroundings(air, special, lowCeiling);
    }

    private static int floor(final double value) {
        return (int) Math.floor(value);
    }

    /** Blocks that carry, slow down, push or bounce players. */
    private static boolean special(final Material type) {
        return switch (type) {
            case WATER, LAVA, BUBBLE_COLUMN, KELP, KELP_PLANT, SEAGRASS, TALL_SEAGRASS, COBWEB, SLIME_BLOCK, HONEY_BLOCK, SCAFFOLDING, POWDER_SNOW, SWEET_BERRY_BUSH,
                ICE, PACKED_ICE, BLUE_ICE, FROSTED_ICE, SOUL_SAND, SOUL_SOIL, PISTON, STICKY_PISTON, PISTON_HEAD, MOVING_PISTON, END_GATEWAY -> true;
            default -> Tag.CLIMBABLE.isTagged(type) || Tag.BEDS.isTagged(type);
        };
    }

    private static boolean standsOnEntity(final Player player) {
        for (final Entity entity : player.getNearbyEntities(2, 2, 2)) {
            if (entity instanceof Boat || entity instanceof Shulker || entity.getType().name().equals("HAPPY_GHAST")) {
                return true;
            }
        }
        return false;
    }

    // ---- hits ----

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHit(final PrePlayerAttackEntityEvent event) {
        final Player player = event.getPlayer();
        final Watch watch = this.players.get(player.getUniqueId());
        if (!enabled || watch == null) {
            return;
        }
        if (this.now < watch.noHitsUntil) {
            event.setCancelled(true);
            return;
        }
        if (!(event.getAttacked() instanceof final Player victim) || player.getGameMode() == GameMode.CREATIVE || player.isInsideVehicle() || victim.isInsideVehicle()
            || player.isGliding() || victim.isGliding() || player.hasPermission("tyrian.budly.bypass")) {
            return;
        }
        if (watch.opponent != victim && watch.duel != null) {
            watch.duel.interrupt();
        }
        watch.opponent = victim;
        watch.opponentUntil = this.now + 60;
        final Watch target = this.players.get(victim.getUniqueId());
        if (target == null || target.history.size() < 10) {
            return;
        }
        // The attacker saw the victim where it was some ticks ago. Every place it had since then counts.
        final int window = Math.min(HISTORY, pingTicks(player) + 10);
        final List<Spot> places = target.history.stream().limit(window).toList();
        final BoundingBox box = victim.getBoundingBox();
        final double width = box.getWidthX() + 0.2;
        final double height = Math.max(box.getHeight(), 1.8) + 0.1;
        final Location location = player.getLocation();
        double nearest = Double.MAX_VALUE;
        for (final double eye : new double[]{player.getEyeHeight(), 1.62, 1.27}) {
            for (final Spot spot : places) {
                nearest = Math.min(nearest, Aim.distance(location.getX(), location.getY() + eye, location.getZ(), spot.x, spot.y, spot.z, width, height));
            }
        }
        if (!Engine.active() && nearest > value(player, Attribute.ENTITY_INTERACTION_RANGE, 3) + 0.3) {
            this.fail(watch, Check.REACH, String.format(Locale.ROOT, "hit from %.1f blocks away", nearest));
            if (this.now < watch.noHitsUntil) {
                event.setCancelled(true);
                return;
            }
        }
        if (nearest > 1 && watch.hits.size() < 40) {
            watch.hits.add(new Hit(this.now + 3, location.getX(), location.getY() + player.getEyeHeight(), location.getZ(), location.getYaw(), location.getPitch(), places, width, height));
        }
    }

    private void aim(final Watch watch, final Hit hit) {
        double best = Double.MAX_VALUE;
        for (final Spot spot : hit.target) {
            best = Math.min(best, Aim.angle(hit.eyeX, hit.eyeY, hit.eyeZ, hit.yaw, hit.pitch, spot.x, spot.y, spot.z, hit.width, hit.height));
            for (final float[] view : watch.views) {
                best = Math.min(best, Aim.angle(hit.eyeX, hit.eyeY, hit.eyeZ, view[0], view[1], spot.x, spot.y, spot.z, hit.width, hit.height));
            }
        }
        if (best > 35) {
            this.fail(watch, Check.AIM, "hit a player " + Math.round(best) + " degrees outside of the view");
        }
    }

    // ---- results ----

    /** A tenth of a block too much in one tick is no rounding mistake any more, so it counts like many small ones. */
    static double weight(final Engine.Flag flag) {
        if (!flag.check().equals("Simulation")) {
            return 1;
        }
        try {
            return Double.parseDouble(flag.details().split(" ", 2)[0]) >= 0.1 ? 5 : 1;
        } catch (final NumberFormatException ex) {
            return 1;
        }
    }

    private void fail(final Watch watch, final Check check, final String reason) {
        this.fail(watch, check, 1, reason);
    }

    private void fail(final Watch watch, final Check check, final double weight, final String reason) {
        final Player player = watch.player;
        if (!check.enabled || check.replacedByEngine() && Engine.active() || player.hasPermission("tyrian.budly.bypass")) {
            return;
        }
        final double times = watch.failed.merge(check, weight, Double::sum);
        final int count = (int) Math.ceil(times);
        if (count <= 5 || count % 10 < weight) { // movement can fail twenty times per second
            this.lines.add(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + player.getName() + " " + check.key() + " #" + count + ": " + reason + ", ping " + player.getPing());
        }
        if (times < check.alertAt - 0.5) { // some of it may be forgotten already
            return;
        }
        if (count >= watch.alerted.getOrDefault(check, 0) + (watch.alerted.containsKey(check) ? Math.max(5, check.alertAt) : 0)) {
            watch.alerted.put(check, count);
            Alerts.send("BuDly", player.getName() + " failed " + check.key() + " " + count + " times: " + reason + ". Watch the player before you punish");
        }
        if (action.equals("alert")) {
            return;
        }
        switch (check) {
            case FLY, SPEED, HIGH_JUMP, NO_FALL, TIMER -> {
                if (watch.safe != null && watch.safe.getWorld() == player.getWorld()) {
                    final Location back = watch.safe;
                    Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> player.teleport(back));
                }
            }
            case AUTO_CLICKER, AIM, MULTI_HIT, NO_SWING, REACH, HITBOX -> watch.noHitsUntil = this.now + 40;
            default -> {
                // The engine already pulls the player back or cancels the packet. The network only gives a hint to staff.
            }
        }
        if (action.equals("kick") && check != Check.AI_AIM && times >= check.alertAt * kickAt / 3.0) {
            watch.failed.clear();
            Alerts.send("BuDly", player.getName() + " was kicked for " + check.key());
            Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> player.kick(Messages.get(player, "budly-kick")));
        }
    }

    /** Lines for /budly <player>, null if the player is not watched. */
    public List<String> report(final Player player) {
        final Watch watch = this.players.get(player.getUniqueId());
        if (watch == null) {
            return null;
        }
        final List<String> report = new ArrayList<>();
        report.add(String.format(Locale.ROOT, "Clicks per second: %.1f now, %.1f highest", watch.clicks.rate(), watch.clicks.highest()));
        report.add(watch.clicks.lastDrift() < 0 ? "Rhythm: not enough clicks in a row yet"
            : String.format(Locale.ROOT, "Rhythm: %.2f (a machine is near 0.3 or below, people are mostly above 0.6)", watch.clicks.lastDrift()));
        if (watch.duel != null && aiEnabled) {
            report.add(Double.isNaN(watch.duel.score()) ? "AI: not enough fighting yet"
                : String.format(Locale.ROOT, "AI: score %.1f after %d of 8 fights of 2 seconds (alert above %.1f)", watch.duel.score(), watch.duel.judged(), AI_LIMIT));
        }
        report.add("Ping: " + player.getPing() + " ms");
        boolean any = false;
        for (final Map.Entry<Check, Double> entry : watch.failed.entrySet()) {
            if (entry.getValue() >= 0.5) {
                report.add("Failed " + entry.getKey().key() + ": " + (int) Math.ceil(entry.getValue()) + " times lately");
                any = true;
            }
        }
        if (!any) {
            report.add("Nothing suspicious lately");
        }
        return report;
    }

    /** Names of players who failed something lately. */
    public List<String> suspects() {
        return this.players.values().stream().filter(watch -> watch.failed.values().stream().anyMatch(times -> times >= 0.5)).map(watch -> watch.player.getName()).sorted().toList();
    }

    public void flush(final boolean immediately) {
        if (this.lines.isEmpty()) {
            return;
        }
        final List<String> text = List.copyOf(this.lines);
        this.lines.clear();
        final Runnable write = () -> {
            synchronized (BuDly.class) {
                try {
                    Files.createDirectories(FILE.getParent());
                    Files.write(FILE, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (final IOException ex) {
                    LOGGER.error("Could not write {}", FILE, ex);
                }
            }
        };
        if (immediately) {
            write.run();
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(TyrianPlugin.INSTANCE, write);
        }
    }
}
