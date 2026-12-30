package com.tyrianplugins.tyrian.grief;

import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.security.Alerts;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Feeds the block log, limits new players, and notices when somebody tears down other people's builds. */
public final class GriefGuard implements Listener {

    private static final Set<Material> DANGEROUS = Set.of(Material.TNT, Material.TNT_MINECART, Material.LAVA_BUCKET, Material.FLINT_AND_STEEL,
        Material.FIRE_CHARGE, Material.END_CRYSTAL, Material.RESPAWN_ANCHOR, Material.WITHER_SKELETON_SKULL);
    private static final long WINDOW = 60_000;

    private static int newPlayerMinutes;
    private static int limit;
    private static boolean stop;
    private static int stopMinutes;
    private static List<String> harmless = List.of();

    private final BlockLog log;
    private final Map<UUID, Deque<Long>> foreign = new HashMap<>();
    private final Map<UUID, Long> stoppedUntil = new HashMap<>();

    public GriefGuard(final BlockLog log) {
        this.log = log;
    }

    public static void reload() {
        BlockLog.reload();
        newPlayerMinutes = TyrianConfig.integer("anti-grief.new-player-minutes", 0, 100_000);
        limit = TyrianConfig.integer("anti-grief.detector.blocks-per-minute", 0, 100_000);
        stop = TyrianConfig.mode("anti-grief.detector.action", List.of("alert", "stop"), "alert").equals("stop");
        stopMinutes = TyrianConfig.integer("anti-grief.detector.stop-minutes", 1, 10_000);
        harmless = TyrianConfig.names("anti-grief.no-block-damage-from");
    }

    // ---- limits ----

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreakCheck(final BlockBreakEvent event) {
        if (this.isStopped(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlaceCheck(final BlockPlaceEvent event) {
        if (this.isStopped(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    private boolean isStopped(final Player player) {
        final Long until = this.stoppedUntil.get(player.getUniqueId());
        if (until == null) {
            return false;
        }
        if (until < System.currentTimeMillis()) {
            this.stoppedUntil.remove(player.getUniqueId());
            return false;
        }
        player.sendActionBar(MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.grief-stopped")));
        return true;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onUse(final PlayerInteractEvent event) {
        final Player player = event.getPlayer();
        if (newPlayerMinutes <= 0 || event.getAction() != Action.RIGHT_CLICK_BLOCK || !DANGEROUS.contains(event.getMaterial()) || player.hasPermission("tyrian.grief.bypass")) {
            return;
        }
        final int left = newPlayerMinutes - player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200; // counts ticks despite its name
        if (left > 0) {
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            player.sendActionBar(MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.grief-new-player"), Placeholder.unparsed("minutes", String.valueOf(left))));
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onExplode(final EntityExplodeEvent event) {
        if (harmless.contains(event.getEntityType().name().toLowerCase(Locale.ROOT))) {
            event.blockList().clear();
        }
    }

    // ---- log ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(final BlockBreakEvent event) {
        final Block block = event.getBlock();
        this.countForeign(event.getPlayer(), block);
        this.removed(event.getPlayer().getName(), block);
        final Block other = otherHalf(block);
        if (other != null) {
            this.removed(event.getPlayer().getName(), other);
        }
    }

    private void removed(final String player, final Block block) {
        this.log.add(player, block, block.getBlockData(), Material.AIR.createBlockData(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(final BlockPlaceEvent event) {
        if (event instanceof final BlockMultiPlaceEvent multiple) {
            multiple.getReplacedBlockStates().forEach(old -> this.log.add(event.getPlayer().getName(), old.getBlock(), old.getBlockData(), old.getBlock().getBlockData(), true));
        } else {
            this.log.add(event.getPlayer().getName(), event.getBlock(), event.getBlockReplacedState().getBlockData(), event.getBlockPlaced().getBlockData(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEmpty(final PlayerBucketEmptyEvent event) {
        final Material liquid = event.getBucket() == Material.LAVA_BUCKET ? Material.LAVA : event.getBucket() == Material.POWDER_SNOW_BUCKET ? Material.POWDER_SNOW : Material.WATER;
        if (event.getBlock().getType().isAir() || event.getBlock().isReplaceable()) {
            this.log.add(event.getPlayer().getName(), event.getBlock(), event.getBlock().getBlockData(), liquid.createBlockData(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFill(final PlayerBucketFillEvent event) {
        if (event.getBlock().isLiquid()) {
            this.removed(event.getPlayer().getName(), event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExploded(final EntityExplodeEvent event) {
        if (!BlockLog.enabled()) {
            return;
        }
        final Player culprit = culprit(event.getEntity());
        final String name = culprit == null ? "#" + event.getEntityType().name().toLowerCase(Locale.ROOT) : culprit.getName();
        for (final Block block : event.blockList()) {
            if (!block.getType().isAir() && block.getType() != Material.TNT) { // TNT is not destroyed, it goes off
                if (culprit != null) {
                    this.countForeign(culprit, block);
                }
                this.removed(name, block);
            }
        }
    }

    private static Player culprit(final Entity entity) {
        final Object source = switch (entity) {
            case final TNTPrimed tnt -> tnt.getSource();
            case final Creeper creeper -> creeper.getIgniter() != null ? creeper.getIgniter() : creeper.getTarget();
            case final Projectile projectile -> projectile.getShooter();
            default -> null;
        };
        return source instanceof final Player player ? player : null;
    }

    /** Doors, tall flowers and beds disappear in one piece, but only one half gets an event. */
    private static Block otherHalf(final Block block) {
        final BlockData data = block.getBlockData();
        if (data instanceof final Bed bed) {
            return same(block, bed.getPart() == Bed.Part.FOOT ? bed.getFacing() : bed.getFacing().getOppositeFace());
        }
        if (data instanceof final Bisected half && !(data instanceof Stairs) && !(data instanceof TrapDoor)) {
            return same(block, half.getHalf() == Bisected.Half.BOTTOM ? BlockFace.UP : BlockFace.DOWN);
        }
        return null;
    }

    private static Block same(final Block block, final BlockFace side) {
        final Block other = block.getRelative(side);
        return other.getType() == block.getType() ? other : null;
    }

    // ---- detector ----

    private void countForeign(final Player player, final Block block) {
        if (limit <= 0 || player.hasPermission("tyrian.grief.bypass")) {
            return;
        }
        final String owner = this.log.ownerOf(block);
        if (owner == null || owner.equalsIgnoreCase(player.getName())) {
            return;
        }
        final long now = System.currentTimeMillis();
        final Deque<Long> times = this.foreign.computeIfAbsent(player.getUniqueId(), id -> new ArrayDeque<>());
        times.addLast(now);
        while (!times.isEmpty() && times.peekFirst() < now - WINDOW) {
            times.removeFirst();
        }
        if (times.size() < limit) {
            return;
        }
        times.clear();
        if (stop) {
            this.stoppedUntil.put(player.getUniqueId(), now + stopMinutes * 60_000L);
        }
        Alerts.send("Possible griefing", player.getName() + " removed " + limit + " blocks of " + owner + " and maybe others within a minute at "
            + block.getWorld().getName() + " " + block.getX() + " " + block.getY() + " " + block.getZ()
            + (stop ? ". Building is stopped for " + stopMinutes + " minutes" : "") + ". To undo: /tyrian rollback " + player.getName() + " 10");
    }

    @EventHandler
    public void onQuit(final PlayerQuitEvent event) {
        this.foreign.remove(event.getPlayer().getUniqueId()); // a stop stays, so that rejoining does not help
    }
}
