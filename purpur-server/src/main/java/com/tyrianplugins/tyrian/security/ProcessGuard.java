package com.tyrianplugins.tyrian.security;

import com.tyrianplugins.tyrian.TyrianConfig;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Plugins almost never need to start programs on the machine; malware almost always does. */
final class ProcessGuard {

    private static volatile String mode = "block";

    private ProcessGuard() {
    }

    static void reload() {
        mode = TyrianConfig.mode("security.process-guard", List.of("off", "alert", "block"), "block");
    }

    static void check(final List<String> command) throws IOException {
        check(String.join(" ", command));
    }

    static void check(final String command) throws IOException {
        final String plugin = OpGuard.callingPlugin();
        if (plugin == null || Containment.trusted(plugin) || !Containment.contained(plugin) && "off".equals(mode)) {
            return;
        }
        final boolean block = "block".equals(mode) || Containment.contained(plugin);
        Alerts.limited(block ? "Blocked plugin" : "Suspicious plugin", plugin + (block ? " tried to start" : " started") + " a program: " + command);
        Containment.report(plugin, Containment.Evidence.PROCESS);
        if (block) {
            throw new IOException("Tyrian does not allow " + plugin.toLowerCase(Locale.ROOT) + " to start programs");
        }
    }
}
