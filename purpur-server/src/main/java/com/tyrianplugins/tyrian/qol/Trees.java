package com.tyrianplugins.tyrian.qol;

import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.TyrianPlugin;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.LeavesDecayEvent;

/** Tree feller and fast leaf decay. */
public final class Trees implements Listener {

    private static final BlockFace[] SIDES = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
    /** Keeps a huge forest from flooding the scheduler; anything above this decays at vanilla speed. */
    private static final int MAX_PENDING = 4096;

    private static boolean feller;
    private static int maxLogs;
    private static boolean fastDecay;

    private final Set<Block> pending = new HashSet<>();
    private boolean felling;

    public static void reload() {
        feller = TyrianConfig.bool("qol.tree-feller.enabled");
        maxLogs = TyrianConfig.integer("qol.tree-feller.max-logs", 1, 1024);
        fastDecay = TyrianConfig.bool("qol.fast-leaf-decay");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(final BlockBreakEvent event) {
        final Block block = event.getBlock();
        if (!Tag.LOGS.isTagged(block.getType())) {
            return;
        }
        this.decayAround(block);
        final Player player = event.getPlayer();
        if (!feller || this.felling || player.isSneaking() || player.getGameMode() == GameMode.CREATIVE || !holdsAxe(player)) {
            return;
        }
        final List<Block> logs = tree(block, maxLogs);
        if (logs.isEmpty()) {
            return;
        }
        Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, () -> {
            this.felling = true;
            try {
                for (final Block log : logs) {
                    if (!player.isOnline() || player.isDead() || !holdsAxe(player)) {
                        return; // the axe broke
                    }
                    if (Tag.LOGS.isTagged(log.getType())) {
                        player.breakBlock(log); // costs durability and asks protection plugins, like a normal break
                    }
                }
            } finally {
                this.felling = false;
            }
        });
    }

    private static boolean holdsAxe(final Player player) {
        return Tag.ITEMS_AXES.isTagged(player.getInventory().getItemInMainHand().getType());
    }

    /** The other logs of the tree, or nothing if no natural leaves touch them (player-built houses). */
    private static List<Block> tree(final Block start, final int max) {
        final Material type = start.getType();
        final List<Block> logs = new ArrayList<>();
        final Set<Block> seen = new HashSet<>(Set.of(start));
        final ArrayDeque<Block> queue = new ArrayDeque<>(List.of(start));
        boolean natural = false;
        while (!queue.isEmpty() && logs.size() < max) {
            final Block log = queue.poll();
            for (int x = -1; x <= 1; x++) {
                for (int y = -1; y <= 1; y++) {
                    for (int z = -1; z <= 1; z++) {
                        final Block near = log.getRelative(x, y, z);
                        if (logs.size() >= max || !near.getWorld().isChunkLoaded(near.getX() >> 4, near.getZ() >> 4) || !seen.add(near)) {
                            continue;
                        }
                        if (near.getType() == type) {
                            logs.add(near);
                            queue.add(near);
                        } else if (!natural && near.getBlockData() instanceof final Leaves leaves && !leaves.isPersistent()) {
                            natural = true;
                        }
                    }
                }
            }
        }
        return natural ? logs : List.of();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(final LeavesDecayEvent event) {
        this.decayAround(event.getBlock());
    }

    private void decayAround(final Block block) {
        if (!fastDecay) {
            return;
        }
        for (final BlockFace side : SIDES) {
            final Block near = block.getRelative(side);
            if (this.pending.size() < MAX_PENDING && near.getWorld().isChunkLoaded(near.getX() >> 4, near.getZ() >> 4)
                && near.getBlockData() instanceof final Leaves leaves && !leaves.isPersistent() && this.pending.add(near)) {
                this.check(near, 2);
            }
        }
    }

    /** Leaves need some ticks to notice that their log is gone, so look more than once. */
    private void check(final Block leaf, final int triesLeft) {
        Bukkit.getScheduler().runTaskLater(TyrianPlugin.INSTANCE, () -> {
            if (!leaf.getWorld().isChunkLoaded(leaf.getX() >> 4, leaf.getZ() >> 4)
                || !(leaf.getBlockData() instanceof final Leaves leaves) || leaves.isPersistent()) {
                this.pending.remove(leaf);
            } else if (leaves.getDistance() < 7) {
                if (triesLeft > 0) {
                    this.check(leaf, triesLeft - 1);
                } else {
                    this.pending.remove(leaf);
                }
            } else {
                this.pending.remove(leaf);
                if (new LeavesDecayEvent(leaf).callEvent()) { // our own listener continues with the neighbours
                    leaf.breakNaturally();
                }
            }
        }, ThreadLocalRandom.current().nextInt(8, 20));
    }
}
