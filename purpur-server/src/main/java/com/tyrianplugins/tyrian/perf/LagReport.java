package com.tyrianplugins.tyrian.perf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.Hopper;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;

/** /tyrian lag: the chunks with the most to do. Counts, not measured time; use spark for exact numbers. */
public final class LagReport {

    private static final int SHOWN = 8;

    private record Busy(Chunk chunk, int entities, int blocks, int hoppers, String mostCommon) {
        int weight() {
            return this.entities + this.blocks / 4 + this.hoppers * 2;
        }
    }

    private LagReport() {
    }

    public static void send(final CommandSender sender) {
        final List<Busy> chunks = new ArrayList<>();
        for (final World world : Bukkit.getWorlds()) {
            int entities = 0;
            for (final Chunk chunk : world.getLoadedChunks()) {
                final Entity[] inChunk = chunk.getEntities();
                final BlockState[] states = chunk.getTileEntities(false);
                entities += inChunk.length;
                if (inChunk.length + states.length < 20) {
                    continue;
                }
                int hoppers = 0;
                for (final BlockState state : states) {
                    hoppers += state instanceof Hopper ? 1 : 0;
                }
                chunks.add(new Busy(chunk, inChunk.length, states.length, hoppers, mostCommon(inChunk)));
            }
            sender.sendMessage(Component.text(world.getName() + ": " + world.getLoadedChunks().length + " chunks, " + entities + " entities", NamedTextColor.GRAY));
        }
        chunks.sort(Comparator.comparingInt(Busy::weight).reversed());
        if (chunks.isEmpty()) {
            sender.sendMessage(Component.text("No crowded chunks", NamedTextColor.GREEN));
        }
        for (final Busy busy : chunks.subList(0, Math.min(SHOWN, chunks.size()))) {
            final int x = busy.chunk.getX() * 16 + 8;
            final int z = busy.chunk.getZ() * 16 + 8;
            sender.sendMessage(Component.text(busy.chunk.getWorld().getName() + " " + x + " " + z, NamedTextColor.WHITE)
                .clickEvent(ClickEvent.suggestCommand("/execute in " + busy.chunk.getWorld().getKey() + " run tp @s " + x + " ~ " + z))
                .append(Component.text(": " + busy.entities + " entities" + busy.mostCommon + ", " + busy.blocks + " block entities, " + busy.hoppers + " hoppers", NamedTextColor.GRAY)));
        }
    }

    private static String mostCommon(final Entity[] entities) {
        final Map<String, Integer> counts = new HashMap<>();
        for (final Entity entity : entities) {
            counts.merge(entity.getType().name().toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(entry -> " (" + entry.getValue() + " " + entry.getKey() + ")").orElse("");
    }
}
