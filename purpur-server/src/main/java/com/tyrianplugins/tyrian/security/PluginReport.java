package com.tyrianplugins.tyrian.security;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** Everything Tyrian knows about a plugin, in one place. */
public final class PluginReport {

    public record Summary(String plugin, int points, boolean contained) {
    }

    private static final int HOSTS_SHOWN = 15;

    private PluginReport() {
    }

    /** All plugins, the most suspicious first. */
    public static List<Summary> all() {
        final List<Summary> summaries = new ArrayList<>();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            summaries.add(new Summary(plugin.getName(), Containment.points(plugin.getName()), Containment.contained(plugin.getName())));
        }
        summaries.sort(Comparator.comparingInt(Summary::points).reversed().thenComparing(Summary::plugin));
        return summaries;
    }

    /** Null if there is no such plugin. */
    public static List<String> of(final String wanted) {
        Plugin plugin = null;
        for (final Plugin candidate : Bukkit.getPluginManager().getPlugins()) {
            if (candidate.getName().equalsIgnoreCase(wanted)) {
                plugin = candidate;
            }
        }
        final String name = plugin == null ? wanted : plugin.getName();
        final List<String> jar = PluginScanner.describe(name);
        if (plugin == null && jar.isEmpty()) {
            return null;
        }
        final List<String> lines = new ArrayList<>();
        if (plugin != null) {
            lines.add("Version " + plugin.getPluginMeta().getVersion() + (plugin.getPluginMeta().getAuthors().isEmpty() ? "" : " by " + String.join(", ", plugin.getPluginMeta().getAuthors())));
        }
        lines.addAll(jar);
        lines.add("Total: " + Containment.points(name) + " of " + Containment.limit() + " points until it is contained");
        lines.addAll(Containment.describe(name));
        final Map<String, Firewall.Contact> hosts = Firewall.connections().getOrDefault(name, Map.of());
        lines.add(hosts.isEmpty() ? "Contacted no website so far" : "Contacted " + hosts.size() + " hosts:");
        hosts.entrySet().stream().sorted(Comparator.comparingInt((Map.Entry<String, Firewall.Contact> entry) -> entry.getValue().count()).reversed()).limit(HOSTS_SHOWN)
            .forEach(entry -> lines.add("  " + entry.getKey() + ", " + entry.getValue().count() + "x" + (entry.getValue().blocked() ? ", blocked" : "")));
        if (Firewall.isListening(name)) {
            lines.add("Opens a network port of its own");
        }
        return lines;
    }
}
