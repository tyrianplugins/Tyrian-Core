package com.tyrianplugins.tyrian.antibot;

import com.tyrianplugins.tyrian.Messages;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.security.Alerts;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.server.ServerListPingEvent;

/** Decides who gets in, before the player is loaded. Runs on login threads, so everything here is synchronized. */
public final class JoinGate implements Listener {

    private static final long SECOND = 1000L;
    private static final long WINDOW = 10 * SECOND;
    private static final long QUIET = 60 * SECOND;
    /** How long the second join may take, and how long somebody who came back needs no new check. */
    private static final long REJOIN_TIME = 10 * 60 * SECOND;
    /** Faster than this is a script that reconnects at once. */
    private static final long REJOIN_MINIMUM = SECOND;
    private static final int MAX_TRACKED = 50_000;

    private record FirstJoin(long time, InetAddress address) {
    }

    private static volatile boolean enabled;
    private static volatile String rejoin = "always";
    private static volatile int perAddress;
    private static volatile int attackAt;
    private static volatile int attackLimit;
    private static volatile int sameNames;

    private final MovementCheck movement;
    private final NamePatterns patterns = new NamePatterns(60 * SECOND, REJOIN_TIME);
    private final Map<UUID, FirstJoin> firstJoins = new HashMap<>();
    private final Map<InetAddress, Deque<Long>> perAddressJoins = new HashMap<>();
    private final Map<InetAddress, Long> pings = new HashMap<>();
    private final Deque<Long> newJoins = new ArrayDeque<>();
    private final Deque<Long> admitted = new ArrayDeque<>();
    private long attackSince;
    private long attackLastJoin;
    private long forcedUntil;
    private int refused;

    public JoinGate(final MovementCheck movement) {
        this.movement = movement;
    }

    public static void reload() {
        enabled = TyrianConfig.bool("antibot.enabled");
        rejoin = TyrianConfig.mode("antibot.rejoin", List.of("always", "attack", "off"), "always");
        perAddress = TyrianConfig.integer("antibot.joins-per-ip", 0, 10_000);
        attackAt = TyrianConfig.integer("antibot.attack-at", 1, 100_000);
        attackLimit = TyrianConfig.integer("antibot.attack-join-limit", 1, 100_000);
        sameNames = TyrianConfig.integer("antibot.similar-names", 0, 1000);
    }

    @EventHandler
    public void onPing(final ServerListPingEvent event) {
        if (enabled) {
            synchronized (this) {
                bound(this.pings);
                this.pings.put(event.getAddress(), System.currentTimeMillis());
            }
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onLogin(final AsyncPlayerPreLoginEvent event) {
        if (!enabled || event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        final boolean known = this.isKnown(event.getUniqueId());
        final String refusal = this.check(event.getName(), event.getUniqueId(), event.getAddress(), known, System.currentTimeMillis());
        if (refusal != null) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Messages.beforeJoin(refusal));
        }
    }

    /** Played before and did not fail the movement check then. */
    private boolean isKnown(final UUID id) {
        final OfflinePlayer player = Bukkit.getOfflinePlayer(id);
        return player.isWhitelisted() || player.isOp() || player.hasPlayedBefore() && !this.movement.isPending(id);
    }

    /** Returns the message to refuse with, or null to let the player in. */
    synchronized String check(final String name, final UUID id, final InetAddress address, final boolean known, final long now) {
        // Behind a proxy without IP forwarding everyone has the proxy's address, so limits per address would hit everyone.
        final boolean shared = address.isLoopbackAddress() || address.isSiteLocalAddress();
        if (perAddress > 0 && !shared) {
            bound(this.perAddressJoins);
            final Deque<Long> joins = this.perAddressJoins.computeIfAbsent(address, key -> new ArrayDeque<>());
            if (count(joins, now) > perAddress) {
                return this.refuse("antibot-too-fast");
            }
        }
        if (known) {
            return null;
        }

        if (count(this.newJoins, now) >= attackAt && this.attackSince == 0) {
            this.attackSince = now;
            this.refused = 0;
            Alerts.send("Bot attack", this.newJoins.size() + " new players in 10 seconds. Attack mode is on until it is quiet for a minute");
        }
        if (this.attackSince != 0) {
            this.attackLastJoin = now;
        }

        final NamePatterns.Result result = this.patterns.check(name, sameNames, now);
        if (result != NamePatterns.Result.OK) {
            if (result == NamePatterns.Result.NEWLY_BLOCKED) {
                Alerts.send("Bot names", "Many names like " + name + " are joining. New players with such names are refused for 10 minutes");
            }
            return this.refuse("antibot-name");
        }

        final boolean attack = this.attackSince != 0;
        if (rejoin.equals("always") || rejoin.equals("attack") && attack) {
            bound(this.firstJoins);
            final FirstJoin first = this.firstJoins.get(id);
            if (first == null || !first.address.equals(address) || now - first.time > REJOIN_TIME) {
                this.firstJoins.put(id, new FirstJoin(now, address));
                return this.refuse(attack ? "antibot-rejoin-refresh" : "antibot-rejoin");
            }
            if (now - first.time < REJOIN_MINIMUM) {
                return this.refuse("antibot-rejoin");
            }
            if (attack && this.pings.getOrDefault(address, 0L) < first.time) {
                return this.refuse("antibot-rejoin-refresh");
            }
        }
        if (attack && count(this.admitted, now) > attackLimit) {
            return this.refuse("antibot-busy");
        }
        return null;
    }

    private String refuse(final String message) {
        this.refused++;
        return message;
    }

    /** Adds this moment and returns how many there were in the last 10 seconds. */
    private static int count(final Deque<Long> times, final long now) {
        times.addLast(now);
        while (times.peekFirst() < now - WINDOW) {
            times.removeFirst();
        }
        return times.size();
    }

    private static void bound(final Map<?, ?> map) {
        if (map.size() > MAX_TRACKED) {
            map.clear();
        }
    }

    /** Once per second. */
    public synchronized void tick(final long now) {
        if (this.attackSince != 0 && now > this.forcedUntil && now - this.attackLastJoin > QUIET) {
            this.end(now);
        }
    }

    private void end(final long now) {
        Alerts.send("Bot attack over", "It lasted " + (now - this.attackSince) / 60_000 + " minutes, " + this.refused + " joins were refused");
        this.attackSince = 0;
        this.forcedUntil = 0;
        this.newJoins.clear();
    }

    public synchronized void force(final boolean on) {
        final long now = System.currentTimeMillis();
        if (!on) {
            if (this.attackSince != 0) {
                this.end(now);
            }
            return;
        }
        if (this.attackSince == 0) {
            this.attackSince = now;
            this.refused = 0;
        }
        this.attackLastJoin = now;
        this.forcedUntil = now + REJOIN_TIME;
    }

    public synchronized String describe() {
        return !enabled ? "off" : this.attackSince != 0 ? "attack mode, " + this.refused + " joins refused" : "on";
    }
}
