package com.tyrianplugins.tyrian.antibot;

import com.tyrianplugins.tyrian.Messages;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.security.Alerts;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.key.Key;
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
    /** An address with this many points is not even listened to for a while. */
    private static final int BLOCK_AT = 10;
    private static final long BLOCK_TIME = 10 * 60 * SECOND;
    private static final int FAILED_CHECK = 5;
    /** New players from one network during an attack, per minute. */
    private static final int PER_NETWORK = 3;
    private static final int FAILURES_FOR_ATTACK = 5;
    private static final Key CHANNELS = Key.key("tyrian", "antibot");

    private static final class Strikes {
        private long since;
        private int points;
    }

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
    private final Map<InetAddress, Strikes> strikes = new HashMap<>();
    /** Also read by the network threads, before a connection costs anything. */
    private final Map<InetAddress, Long> blocked = new ConcurrentHashMap<>();
    private final Map<InetAddress, Deque<Long>> perNetwork = new HashMap<>();
    private final Deque<Long> failures = new ArrayDeque<>();
    private final Deque<Long> newJoins = new ArrayDeque<>();
    private final Deque<Long> admitted = new ArrayDeque<>();
    private long attackSince;
    private long attackLastJoin;
    private long forcedUntil;
    private int refused;

    public JoinGate(final MovementCheck movement) {
        this.movement = movement;
        if (movement != null) {
            movement.gate(this);
        }
    }

    /** Connections from blocked addresses are closed before they send anything. */
    public void listen() {
        ChannelInitializeListenerHolder.addListener(CHANNELS, channel -> {
            if (enabled && channel.remoteAddress() instanceof final InetSocketAddress remote && remote.getAddress() != null && this.isBlocked(remote.getAddress(), System.currentTimeMillis())) {
                channel.close();
            }
        });
    }

    boolean isBlocked(final InetAddress address, final long now) {
        final Long until = this.blocked.get(network(address, 64, 32));
        return until != null && until > now;
    }

    private static boolean isShared(final InetAddress address) {
        return address.isLoopbackAddress() || address.isSiteLocalAddress();
    }

    /** One home gets a whole /64 network of IPv6 addresses, so a single address says nothing there. */
    static InetAddress network(final InetAddress address, final int bits6, final int bits4) {
        final byte[] bytes = address.getAddress();
        final int bits = bytes.length == 16 ? bits6 : bits4;
        for (int i = bits / 8; i < bytes.length; i++) {
            bytes[i] = 0;
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (final UnknownHostException ex) {
            return address;
        }
    }

    private void strike(final InetAddress address, final int points, final long now) {
        if (isShared(address)) {
            return;
        }
        final InetAddress home = network(address, 64, 32);
        bound(this.strikes);
        final Strikes strike = this.strikes.computeIfAbsent(home, key -> new Strikes());
        if (now - strike.since > BLOCK_TIME) {
            strike.since = now;
            strike.points = 0;
        }
        strike.points += points;
        if (strike.points >= BLOCK_AT) {
            this.strikes.remove(home);
            bound(this.blocked);
            this.blocked.put(home, now + BLOCK_TIME);
        }
    }

    /** Somebody got in and then did not move like a real client. */
    synchronized void failed(final InetAddress address, final long now) {
        this.strike(address, FAILED_CHECK, now);
        this.failures.addLast(now);
        while (this.failures.peekFirst() < now - QUIET) {
            this.failures.removeFirst();
        }
        if (this.failures.size() >= FAILURES_FOR_ATTACK && this.attackSince == 0) {
            this.attackSince = now;
            this.attackLastJoin = now;
            this.refused = 0;
            Alerts.send("Bot attack", this.failures.size() + " bots failed the movement check within a minute. Attack mode is on until it is quiet for a minute");
        }
    }

    public synchronized boolean attacked() {
        return this.attackSince != 0;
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
        final boolean shared = isShared(address);
        if (!known && this.isBlocked(address, now)) {
            return this.refuse("antibot-too-fast");
        }
        if (perAddress > 0 && !shared) {
            bound(this.perAddressJoins);
            final Deque<Long> joins = this.perAddressJoins.computeIfAbsent(network(address, 64, 32), key -> new ArrayDeque<>());
            if (count(joins, now) > perAddress) {
                this.strike(address, 2, now);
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
            this.strike(address, 3, now);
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
                this.strike(address, 2, now);
                return this.refuse("antibot-rejoin");
            }
            if (attack && this.pings.getOrDefault(address, 0L) < first.time) {
                this.strike(address, 1, now);
                return this.refuse("antibot-rejoin-refresh");
            }
        }
        if (attack && !shared) {
            bound(this.perNetwork);
            final Deque<Long> joins = this.perNetwork.computeIfAbsent(network(address, 48, 24), key -> new ArrayDeque<>());
            joins.addLast(now);
            while (joins.peekFirst() < now - QUIET) {
                joins.removeFirst();
            }
            if (joins.size() > PER_NETWORK) {
                return this.refuse("antibot-busy");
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
        this.blocked.values().removeIf(until -> until < now);
        if (this.attackSince != 0 && now > this.forcedUntil && now - this.attackLastJoin > QUIET) {
            this.end(now);
        }
    }

    private void end(final long now) {
        Alerts.send("Bot attack over", "It lasted " + (now - this.attackSince) / 60_000 + " minutes, " + this.refused + " joins were refused");
        this.attackSince = 0;
        this.forcedUntil = 0;
        this.newJoins.clear();
        this.failures.clear();
        this.perNetwork.clear();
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
        return !enabled ? "off" : this.attackSince != 0 ? "attack mode, " + this.refused + " joins refused, " + this.blocked.size() + " addresses blocked" : "on";
    }
}
