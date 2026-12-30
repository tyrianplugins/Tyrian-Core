package com.tyrianplugins.tyrian.security;

import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import com.tyrianplugins.tyrian.TyrianConfig;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;

/**
 * Catches plugins that hand out operator, which is what most backdoors end up doing.
 * The calling plugin is found through the call stack, so commands typed by people are never affected.
 */
public final class OpGuard {

    /** "execute as @a run op X" runs "op X". */
    private static final Pattern RUN = Pattern.compile("\\srun\\s+");
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static volatile String mode = "alert";
    private static volatile List<String> trusted = List.of();
    private static volatile List<String> guarded = List.of("deop");

    private OpGuard() {
    }

    public static void reload() {
        mode = TyrianConfig.mode("security.op-guard.mode", List.of("off", "alert", "block"), "alert");
        trusted = TyrianConfig.names("security.op-guard.trusted-plugins");
        guarded = TyrianConfig.names("security.op-guard.guarded-commands");
    }

    public static String mode() {
        return mode;
    }

    /**
     * Storage of the operator list. Commands, the plugin API and direct calls to the server's code all end here,
     * so there is no way around it short of reflection into this map or editing ops.json on disk.
     */
    public static final class GuardedMap<V> extends ConcurrentHashMap<String, V> {

        @Override
        public V put(final String key, final V value) {
            if (!this.containsKey(key)) {
                final String plugin = callingPlugin();
                if (plugin != null && Containment.contained(plugin) || !ApprovedOperators.allows(key, plugin)) {
                    return null;
                }
                if (plugin != null && !"off".equals(mode) && !check(plugin, "gave operator to " + describe(key))) {
                    return null;
                }
                if (plugin != null) {
                    Containment.rememberOperator(plugin, key);
                }
            }
            return super.put(key, value);
        }
    }

    static String describe(final String key) {
        try {
            final String name = Bukkit.getOfflinePlayer(UUID.fromString(key)).getName();
            return name == null ? key : name + " (" + key + ")";
        } catch (final RuntimeException ex) { // not a UUID, or too early during startup
            return key;
        }
    }

    /** Hook in CraftServer#dispatchCommand. Returns false if the command must not run. */
    public static boolean allowDispatch(final CommandSender sender, final String commandLine) {
        final String plugin = sender instanceof ConsoleCommandSender ? callingPlugin() : null;
        if (plugin == null) {
            return true;
        }
        if (Containment.contained(plugin)) {
            return false;
        }
        Containment.rememberCommand(plugin, commandLine);
        if ("off".equals(mode)) {
            return true;
        }
        final String[] parts = RUN.split(commandLine);
        final String label = label(parts[parts.length - 1]);
        if (label.equals("op") || !guarded.contains(label) && !grantsEverything(label, commandLine)) {
            return true; // op itself is caught when it reaches the operator list
        }
        final boolean everything = grantsEverything(label, commandLine);
        final boolean allowed = check(plugin, "ran as console: " + commandLine.trim());
        if (everything && !trusted.contains(plugin.toLowerCase(Locale.ROOT))) {
            Containment.report(plugin, Containment.Evidence.WILDCARD);
        }
        return allowed;
    }

    /** LuckPerms: "lp user X permission set *", also with true or a context after it. */
    static boolean grantsEverything(final String label, final String commandLine) {
        return switch (label) {
            case "lp", "luckperms", "perm", "perms", "permission", "permissions" ->
                List.of(commandLine.trim().split("\\s+")).stream().map(part -> part.replace("\"", "").replace("'", "")).anyMatch("*"::equals)
                    && commandLine.contains(" set");
            default -> false;
        };
    }

    static String label(final String commandLine) {
        String label = commandLine.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (label.startsWith("/")) {
            label = label.substring(1);
        }
        return label.substring(label.indexOf(':') + 1);
    }

    private static boolean check(final String plugin, final String action) {
        if (plugin == null || trusted.contains(plugin.toLowerCase(Locale.ROOT)) || Containment.trusted(plugin)) {
            return true;
        }
        final boolean block = "block".equals(mode);
        Alerts.send(block ? "Blocked plugin" : "Suspicious plugin", plugin + " " + action);
        return !block;
    }

    /** The plugin whose code led to the current call, or null if a person or the server itself did it. */
    public static String callingPlugin() {
        return WALKER.walk(frames -> frames.map(frame -> owner(frame.getDeclaringClass().getClassLoader())).filter(java.util.Objects::nonNull).findFirst())
            .map(loader -> loader.getConfiguration().getName()).orElse(null);
    }

    /** Also finds the plugin behind code that it downloaded and loaded with a class loader of its own. */
    private static ConfiguredPluginClassLoader owner(final ClassLoader start) {
        for (ClassLoader loader = start; loader != null; loader = loader.getParent()) {
            if (loader instanceof final ConfiguredPluginClassLoader plugin) {
                return plugin;
            }
        }
        return null;
    }
}
