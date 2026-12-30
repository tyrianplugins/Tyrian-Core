package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;

/**
 * Gives plugins a stand-in instead of a player's real IP address. The stand-in stays the same for the same
 * address until the next restart, so plugins can still tell whether two players share one.
 */
public final class IpPrivacy {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final long SECRET = new SecureRandom().nextLong();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    private static volatile boolean enabled = true;
    private static volatile List<String> trusted = List.of();

    private IpPrivacy() {
    }

    public static void reload() {
        enabled = TyrianConfig.bool("security.ip-privacy.enabled");
        trusted = TyrianConfig.names("security.ip-privacy.trusted-plugins");
    }

    static boolean mayRead() {
        if (!enabled) {
            return true;
        }
        final String plugin = OpGuard.callingPlugin();
        if (plugin == null || trusted.contains(plugin.toLowerCase(Locale.ROOT)) || Containment.trusted(plugin)) {
            return true;
        }
        if (REPORTED.add(plugin)) {
            LOGGER.warn("[Security] {} reads IP addresses and gets stand-ins instead. If it needs real ones (bans, anti-cheat, login), add it to security.ip-privacy.trusted-plugins", plugin);
        }
        return false;
    }

    static InetSocketAddress mask(final InetSocketAddress real) {
        return real == null || mayRead() ? real : new InetSocketAddress(standIn(real.getAddress()), real.getPort());
    }

    static InetAddress mask(final InetAddress real) {
        return real == null || mayRead() ? real : standIn(real);
    }

    /** From 240.0.0.0/4, which is reserved and never belongs to a real player. */
    static InetAddress standIn(final InetAddress real) {
        long hash = SECRET;
        if (real != null) {
            for (final byte part : real.getAddress()) {
                hash = (hash ^ part) * 0x9E3779B97F4A7C15L;
                hash ^= hash >>> 29;
            }
        }
        try {
            return InetAddress.getByAddress(new byte[]{(byte) (0xF0 | hash >>> 24 & 0x0F), (byte) (hash >>> 16), (byte) (hash >>> 8), (byte) hash});
        } catch (final UnknownHostException ex) {
            throw new IllegalStateException(ex); // only for a wrong array length
        }
    }
}
