package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.slf4j.Logger;

/**
 * The people who may be operator at all, no matter who gives it to them. The list lives in tyrian.yml.
 * A copy of the last known list tells us when somebody changed the file behind our back.
 */
public final class ApprovedOperators {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final String PATH = "security.op-guard.approved-operators";
    private static final Pattern UUID_PATTERN = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final long REPEAT_MILLIS = 60_000;

    private static final Map<String, Long> LAST_ALERT = new ConcurrentHashMap<>();
    private static volatile Map<UUID, String> approved = Map.of();
    private static volatile boolean active;
    /** True during startup: the server may still read ops.json, but plugins cannot slip anyone in before {@link #load()}. */
    private static volatile boolean starting;

    private ApprovedOperators() {
    }

    private static Path snapshot() {
        return TyrianConfig.file().resolveSibling(".tyrian-approved-operators");
    }

    /** Early startup. The server reads ops.json after this, so the current operators are not known yet. */
    public static void prepare() {
        if (!active && TyrianConfig.bool("security.op-guard.require-approval")) {
            final Map<UUID, String> known = TyrianConfig.healthy() ? parse(TyrianConfig.list(PATH)) : readSnapshot();
            approved = known == null ? Map.of() : Map.copyOf(known);
            starting = true;
        }
    }

    /** Runs in the first tick and on every reload, on the main thread. */
    public static void load() {
        starting = false;
        if (!TyrianConfig.bool("security.op-guard.require-approval")) {
            active = false;
            return;
        }
        final Map<UUID, String> known = readSnapshot();
        if (!TyrianConfig.healthy()) {
            // A typo in tyrian.yml must neither remove every operator nor let new ones in.
            if (known != null) {
                approved = known;
                active = true;
            }
            return;
        }

        final Map<UUID, String> configured = parse(TyrianConfig.list(PATH));
        if (known == null && configured.isEmpty()) {
            // First start with this feature: keep the current operators, so nobody is locked out.
            for (final OfflinePlayer operator : Bukkit.getOperators()) {
                configured.put(operator.getUniqueId(), operator.getName() == null ? "unknown" : operator.getName());
            }
            store(configured);
            if (!configured.isEmpty()) {
                Alerts.send("Existing operators approved", String.join(", ", configured.values()) + ". Remove unknown ones in the console with: tyrian op revoke <player>");
            }
        } else {
            final Map<UUID, String> before = known == null ? Map.of() : known;
            configured.forEach((id, name) -> {
                if (!before.containsKey(id)) {
                    Alerts.send("Operator approved", describe(id, name) + " was added to approved-operators in tyrian.yml");
                }
            });
            approved = Map.copyOf(configured);
            writeSnapshot(configured);
        }
        active = true;
        sweep();
    }

    /** Takes operator away from everyone who is not approved. Also catches edits of ops.json and reflection. */
    public static void sweep() {
        if (!active) {
            return;
        }
        for (final OfflinePlayer operator : Bukkit.getOperators()) {
            if (!approved.containsKey(operator.getUniqueId())) {
                operator.setOp(false);
                alert("Operator removed", describe(operator.getUniqueId(), operator.getName()) + " was operator without being approved");
            }
        }
    }

    /** Hook in the operator list. */
    static boolean allows(final String key, final String plugin) {
        if (!active && !(starting && plugin != null)) {
            return true;
        }
        final Matcher matcher = UUID_PATTERN.matcher(key);
        if (matcher.matches() && approved.containsKey(UUID.fromString(key))) {
            return true;
        }
        final String target = OpGuard.describe(key);
        if (plugin != null) {
            alert("Blocked plugin", plugin + " tried to give operator to " + target + ", who is not approved");
        } else {
            alert("Operator refused", target + " is not approved. To allow it, run in the console: tyrian op approve " + key);
        }
        return false;
    }

    public static boolean active() {
        return active;
    }

    public static Map<UUID, String> list() {
        return approved;
    }

    public static boolean approve(final UUID id, final String name) {
        if (approved.containsKey(id)) {
            return false;
        }
        final Map<UUID, String> updated = new LinkedHashMap<>(approved);
        updated.put(id, name);
        store(updated);
        Alerts.send("Operator approved", describe(id, name) + " was approved from the console and can now be given operator");
        return true;
    }

    public static boolean revoke(final UUID id) {
        final Map<UUID, String> updated = new LinkedHashMap<>(approved);
        final String name = updated.remove(id);
        if (name == null) {
            return false;
        }
        store(updated);
        final OfflinePlayer player = Bukkit.getOfflinePlayer(id);
        if (player.isOp()) {
            player.setOp(false);
        }
        Alerts.send("Operator approval revoked", describe(id, name) + " can no longer be operator");
        return true;
    }

    private static void store(final Map<UUID, String> operators) {
        approved = Map.copyOf(operators);
        TyrianConfig.set(PATH, lines(operators));
        TyrianConfig.save();
        writeSnapshot(operators);
    }

    private static String describe(final UUID id, final String name) {
        return (name == null ? "unknown" : name) + " (" + id + ")";
    }

    /** A plugin that retries every tick must not flood Discord. */
    private static void alert(final String title, final String message) {
        final long now = System.currentTimeMillis();
        final Long last = LAST_ALERT.put(title + message, now);
        if (last == null || now - last > REPEAT_MILLIS) {
            Alerts.send(title, message);
        } else {
            LAST_ALERT.put(title + message, last);
        }
    }

    // ---- format: "uuid name" ----

    static Map<UUID, String> parse(final Collection<String> lines) {
        final Map<UUID, String> result = new LinkedHashMap<>();
        for (final String line : lines) {
            final Matcher matcher = UUID_PATTERN.matcher(line);
            if (matcher.find()) {
                final String name = (line.substring(0, matcher.start()) + line.substring(matcher.end())).trim();
                result.put(UUID.fromString(matcher.group()), name.isEmpty() ? "unknown" : name);
            } else if (!line.isBlank()) {
                LOGGER.warn("Ignoring approved operator '{}': it needs a UUID. Use the console command: tyrian op approve <player>", line);
            }
        }
        return result;
    }

    private static List<String> lines(final Map<UUID, String> operators) {
        final List<String> lines = new ArrayList<>();
        operators.forEach((id, name) -> lines.add(id + " " + name));
        return lines;
    }

    private static Map<UUID, String> readSnapshot() {
        try {
            return Files.exists(snapshot()) ? parse(Files.readAllLines(snapshot())) : null;
        } catch (final IOException ex) {
            LOGGER.warn("Could not read {}", snapshot(), ex);
            return Map.of();
        }
    }

    private static void writeSnapshot(final Map<UUID, String> operators) {
        try {
            Files.write(snapshot(), lines(operators));
        } catch (final IOException ex) {
            LOGGER.warn("Could not write {}", snapshot(), ex);
        }
    }
}
