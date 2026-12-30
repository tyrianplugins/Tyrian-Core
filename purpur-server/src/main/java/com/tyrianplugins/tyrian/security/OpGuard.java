package com.tyrianplugins.tyrian.security;

import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import com.tyrianplugins.tyrian.TyrianConfig;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;

/**
 * Catches plugins that hand out operator, which is what most backdoors end up doing.
 * The calling plugin is found through the call stack, so commands typed by people are never affected.
 */
public final class OpGuard {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static volatile String mode = "alert";
    private static volatile List<String> trusted = List.of();
    private static volatile List<String> guarded = List.of("op", "deop");

    private OpGuard() {
    }

    public static void reload() {
        final String configured = TyrianConfig.string("security.op-guard.mode").toLowerCase(Locale.ROOT);
        mode = switch (configured) {
            case "block", "alert" -> configured;
            case "off", "false" -> "off"; // YAML reads an unquoted off as false
            default -> "alert";
        };
        trusted = TyrianConfig.names("security.op-guard.trusted-plugins");
        guarded = TyrianConfig.names("security.op-guard.guarded-commands");
    }

    public static String mode() {
        return mode;
    }

    /** Hook in setOp(true). Returns false if the change must not happen. */
    public static boolean allowOp(final String target) {
        return "off".equals(mode) || check(callingPlugin(), "gave operator to " + target);
    }

    /** Hook in CraftServer#dispatchCommand. Returns false if the command must not run. */
    public static boolean allowDispatch(final CommandSender sender, final String commandLine) {
        if ("off".equals(mode) || !(sender instanceof ConsoleCommandSender) || !guarded.contains(label(commandLine))) {
            return true;
        }
        return check(callingPlugin(), "ran as console: " + commandLine.trim());
    }

    static String label(final String commandLine) {
        String label = commandLine.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (label.startsWith("/")) {
            label = label.substring(1);
        }
        return label.substring(label.indexOf(':') + 1);
    }

    private static boolean check(final String plugin, final String action) {
        if (plugin == null || trusted.contains(plugin.toLowerCase(Locale.ROOT))) {
            return true;
        }
        final boolean block = "block".equals(mode);
        Alerts.send(block ? "Blocked plugin" : "Suspicious plugin", plugin + " " + action);
        return !block;
    }

    private static String callingPlugin() {
        final Optional<ClassLoader> loader = WALKER.walk(frames -> frames.map(frame -> frame.getDeclaringClass().getClassLoader())
            .filter(ConfiguredPluginClassLoader.class::isInstance).findFirst());
        return loader.map(found -> {
            final var plugin = ((ConfiguredPluginClassLoader) found).getPlugin();
            return plugin == null ? "A plugin that is still loading" : plugin.getName();
        }).orElse(null);
    }
}
