package com.tyrianplugins.tyrian.antibot;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.Messages;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.Vector;
import org.slf4j.Logger;

/**
 * Gives new players a tiny push upwards. A real client answers with an arc that fits its strength.
 * Simple bots do not calculate movement at all. Until the arc arrives, the player can only look and walk.
 */
public final class MovementCheck implements Listener, Runnable {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path FILE = Path.of(".tyrian-antibot-pending");
    private static final double SMALLEST_PUSH = 0.22;
    private static final double LARGEST_PUSH = 0.36;
    private static final int TICKS_PER_RUN = 5;
    private static final int TICKS_PER_TRY = 40;

    private static volatile boolean enabled;
    private static int timeoutTicks;
    private static List<String> allowedCommands = List.of();

    private static final class Check {
        private int ticks;
        private double startY = Double.NaN;
        private double highest;
        private boolean rose;
        private double walked;
        private float turned;
        private Arc arc;
        private int arcs;
        /** The push cannot work here, or a login plugin holds the player in place. */
        private boolean loose;
    }

    /** Players being checked right now. The keys are also read by the chat thread. */
    private final Map<UUID, Check> checks = new ConcurrentHashMap<>();
    /** Everyone who joined but never passed. They do not count as known on their next join. */
    private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean changed;
    private JoinGate gate;

    public static void reload() {
        enabled = TyrianConfig.bool("antibot.enabled") && TyrianConfig.bool("antibot.movement-check.enabled");
        timeoutTicks = TyrianConfig.integer("antibot.movement-check.timeout-seconds", 5, 300) * 20;
        allowedCommands = TyrianConfig.names("antibot.movement-check.allowed-commands");
    }

    public MovementCheck() {
        if (Files.exists(FILE)) {
            try {
                for (final String line : Files.readAllLines(FILE)) {
                    this.pending.add(UUID.fromString(line.trim()));
                }
            } catch (final IOException | IllegalArgumentException ex) {
                LOGGER.warn("Could not read {}", FILE, ex);
            }
        }
    }

    void gate(final JoinGate joinGate) {
        this.gate = joinGate;
    }

    boolean isPending(final UUID id) {
        return enabled && this.pending.contains(id);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(final PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        if (!enabled || player.isOp() || player.isWhitelisted() || player.hasPlayedBefore() && !this.pending.contains(player.getUniqueId())) {
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        this.changed |= this.pending.add(player.getUniqueId());
        this.checks.put(player.getUniqueId(), new Check());
    }

    @EventHandler
    public void onQuit(final PlayerQuitEvent event) {
        this.checks.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void run() {
        for (final Map.Entry<UUID, Check> entry : new HashMap<>(this.checks).entrySet()) {
            final Player player = Bukkit.getPlayer(entry.getKey());
            final Check check = entry.getValue();
            if (player == null || !enabled) {
                this.checks.remove(entry.getKey());
                continue;
            }
            if (player.isDead()) {
                continue;
            }
            check.ticks += TICKS_PER_RUN;
            if (check.ticks > timeoutTicks) {
                this.checks.remove(entry.getKey());
                LOGGER.info("[AntiBot] {} did not move like a real client", player.getName());
                if (player.getAddress() != null) {
                    this.gate.failed(player.getAddress().getAddress(), System.currentTimeMillis());
                }
                player.kick(Messages.get(player, "antibot-failed"));
                continue;
            }
            if (check.ticks % 20 == 0) {
                player.sendActionBar(Messages.get(player, "antibot-checking"));
            }
            if (check.ticks % TICKS_PER_TRY == 20) { // the first push comes a second after joining
                check.startY = player.getLocation().getY();
                check.highest = check.startY;
                check.rose = false;
                check.loose |= pushIsUseless(player);
                final double push = ThreadLocalRandom.current().nextDouble(SMALLEST_PUSH, LARGEST_PUSH);
                check.arc = new Arc(push);
                player.setVelocity(new Vector(0, push, 0));
            }
        }
    }

    /** First in line and without ignoring cancelled events, because login plugins cancel all movement. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(final PlayerMoveEvent event) {
        if (this.checks.isEmpty()) {
            return;
        }
        final Check check = this.checks.get(event.getPlayer().getUniqueId());
        if (check == null) {
            return;
        }
        final Player player = event.getPlayer();
        final Location from = event.getFrom();
        final Location to = event.getTo();
        if (check.arc != null && check.arc.move(from.getY(), to.getY())) {
            check.arc = null;
            if (++check.arcs >= (this.gate.attacked() ? 2 : 1)) {
                this.pass(player);
                return;
            }
        }
        if (!check.loose) {
            return;
        }
        // Without the arc, any small jump counts, and so does walking and looking around.
        if (!Double.isNaN(check.startY)) {
            check.highest = Math.max(check.highest, to.getY());
            check.rose |= to.getY() - check.startY >= 0.1;
            if (check.rose && to.getY() <= check.highest - 0.05) {
                this.pass(player);
                return;
            }
        }
        check.walked += Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        check.turned += Math.abs(to.getYaw() - from.getYaw()) + Math.abs(to.getPitch() - from.getPitch());
        if (check.walked > 3 && check.turned > 45) {
            this.pass(player);
        }
    }

    /** Login plugins cancel all movement until the player typed the password, which breaks the arc. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onHeld(final PlayerMoveEvent event) {
        final Check check = event.isCancelled() ? this.checks.get(event.getPlayer().getUniqueId()) : null;
        if (check != null) {
            check.loose = true;
        }
    }

    /** In water, on ladders, under a low ceiling and for Bedrock players. */
    private static boolean pushIsUseless(final Player player) {
        final Location location = player.getLocation();
        return player.getUniqueId().getMostSignificantBits() == 0 || String.valueOf(player.getClientBrandName()).toLowerCase(Locale.ROOT).contains("geyser")
            || player.isInsideVehicle() || !location.getBlock().getType().isAir() && !location.getBlock().getType().isOccluding()
            || !location.clone().add(0, 2, 0).getBlock().isPassable() || !location.clone().add(0, 2.6, 0).getBlock().isPassable();
    }

    private void pass(final Player player) {
        if (player.getClientBrandName() == null) {
            return; // every real client says what it is, long before this
        }
        this.checks.remove(player.getUniqueId());
        this.changed |= this.pending.remove(player.getUniqueId());
        player.sendActionBar(Messages.get(player, "antibot-passed"));
        LOGGER.info("[AntiBot] {} passed the movement check", player.getName());
    }

    // ---- what a player cannot do yet ----

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(final AsyncChatEvent event) {
        this.block(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        final String label = event.getMessage().substring(1).trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (!allowedCommands.contains(label)) {
            this.block(event.getPlayer(), event);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(final BlockBreakEvent event) {
        this.block(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(final BlockPlaceEvent event) {
        this.block(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(final PlayerInteractEvent event) {
        this.block(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(final PlayerDropItemEvent event) {
        this.block(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAttack(final EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof final Player player) {
            this.block(player, event);
        }
    }

    private void block(final Player player, final Cancellable event) {
        if (this.checks.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    // ---- file ----

    public void save(final boolean now) {
        if (!this.changed) {
            return;
        }
        this.changed = false;
        final List<String> lines = this.pending.stream().map(UUID::toString).toList();
        final Runnable write = () -> {
            synchronized (MovementCheck.class) {
                try {
                    Files.write(FILE, lines);
                } catch (final IOException ex) {
                    LOGGER.warn("Could not write {}", FILE, ex);
                }
            }
        };
        if (now) {
            write.run();
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(TyrianPlugin.INSTANCE, write);
        }
    }
}
