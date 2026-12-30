package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.TyrianConfig;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;

/** Records and limits which hosts plugins connect to. Only host names are kept, never paths, tokens or content. */
public final class Firewall {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path LOG = Path.of("logs", "tyrian-firewall.log");
    /** Known malware addresses. Contacting one is treated as proof. */
    private static final List<String> MALWARE = List.of("skyrage.de", "files-8ie.pages.dev", "85.217.144.130");
    /** Services that tell a program the server's own public address. */
    private static final List<String> IP_LOOKUP = List.of("ipify.org", "checkip.amazonaws.com", "checkip.dyndns.org", "icanhazip.com", "ifconfig.me",
        "ifconfig.co", "ident.me", "myexternalip.com", "wtfismyip.com", "ipecho.net", "bot.whatismyipaddress.com", "api.my-ip.io", "ip.seeip.org");

    private static final Map<String, Map<String, Boolean>> SEEN = new ConcurrentHashMap<>();
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(task -> {
        final Thread thread = new Thread(task, "Tyrian firewall log");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile String mode = "log";
    private static volatile List<String> allowed = List.of();
    private static volatile List<String> blocked = List.of();
    private static volatile boolean hideServerIp = true;
    private static boolean installed;

    private Firewall() {
    }

    public static void reload() {
        mode = TyrianConfig.mode("security.firewall.mode", List.of("off", "log", "block"), "log");
        allowed = TyrianConfig.names("security.firewall.allowed-hosts");
        blocked = TyrianConfig.names("security.firewall.blocked-hosts");
        hideServerIp = TyrianConfig.bool("security.firewall.block-server-ip-lookup");
    }

    /** Second net under the bytecode hooks: Java asks this for every java.net connection, also from libraries and reflection. */
    static synchronized void install() {
        if (!installed) {
            installed = true;
            ProxySelector.setDefault(new Selector(ProxySelector.getDefault()));
        }
    }

    static void check(final URL url) throws IOException {
        if (url.getProtocol().equals("http") || url.getProtocol().equals("https") || url.getProtocol().equals("ftp")) {
            check(url.getHost());
        }
    }

    static void check(final SocketAddress address) throws IOException {
        if (address instanceof final InetSocketAddress internet) {
            if (internet.getAddress() != null && isLocal(internet.getAddress())) {
                return;
            }
            check(internet.getHostString());
        }
    }

    static void check(final String rawHost) throws IOException {
        final String plugin = rawHost == null ? null : OpGuard.callingPlugin();
        if (plugin == null) {
            return;
        }
        final String host = normalize(rawHost);
        final boolean contained = Containment.contained(plugin);
        if (!contained && ("off".equals(mode) || isLocal(host) || Containment.trusted(plugin))) {
            return;
        }

        final boolean malware = matches(host, MALWARE);
        final boolean lookup = hideServerIp && matches(host, IP_LOOKUP);
        final boolean block = contained || malware || lookup || matches(host, blocked) || "block".equals(mode) && !matches(host, allowed);
        final boolean first = SEEN.computeIfAbsent(plugin, name -> new ConcurrentHashMap<>()).put(host, block) == null;
        if (first) {
            write(plugin, host, block);
            if (malware) {
                Alerts.send("Blocked plugin", plugin + " tried to contact " + host + ", an address used by known malware");
            } else if (lookup) {
                Alerts.send("Blocked plugin", plugin + " tried to look up the server's own IP address through " + host);
            } else if (block) {
                LOGGER.warn("[Firewall] Blocked {} -> {}", plugin, host);
            } else {
                LOGGER.info("[Firewall] {} -> {}", plugin, host);
            }
        }
        if (malware) {
            Containment.report(plugin, Containment.Evidence.MALWARE_HOST);
        } else if (lookup) {
            Containment.report(plugin, Containment.Evidence.IP_LOOKUP);
        }
        if (block) {
            throw new ConnectException("Blocked by the Tyrian firewall: " + host);
        }
    }

    static String normalize(final String host) {
        String name = host.toLowerCase(Locale.ROOT);
        if (name.startsWith("[") && name.endsWith("]")) {
            name = name.substring(1, name.length() - 1);
        }
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }

    /** "example.com" also covers its subdomains. */
    static boolean matches(final String host, final List<String> list) {
        for (final String entry : list) {
            final String name = entry.startsWith("*.") ? entry.substring(2) : entry;
            if (host.equals(name) || host.endsWith("." + name)) {
                return true;
            }
        }
        return false;
    }

    /** Databases, proxies and panels on the same machine or network are never the firewall's business. */
    static boolean isLocal(final String host) {
        if (host.equals("localhost") || !host.contains(".") && !host.contains(":")) {
            return true;
        }
        if (!host.contains(":") && !host.matches("[0-9.]+")) {
            return false; // a name; do not resolve it here
        }
        try {
            return isLocal(InetAddress.getByName(host)); // a literal address, so no lookup happens
        } catch (final IOException ex) {
            return false;
        }
    }

    private static boolean isLocal(final InetAddress address) {
        final byte[] raw = address.getAddress();
        return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress()
            || raw.length == 16 && (raw[0] & 0xFE) == 0xFC;
    }

    /** Plugin -> host -> blocked. */
    public static Map<String, Map<String, Boolean>> connections() {
        final Map<String, Map<String, Boolean>> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        SEEN.forEach((plugin, hosts) -> copy.put(plugin, new TreeMap<>(hosts)));
        return copy;
    }

    private static void write(final String plugin, final String host, final boolean block) {
        final String line = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + (block ? " BLOCKED " : " allowed ") + plugin + " -> " + host + System.lineSeparator();
        WRITER.execute(() -> {
            try {
                Files.createDirectories(LOG.getParent());
                Files.writeString(LOG, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (final IOException ex) {
                LOGGER.warn("Could not write {}", LOG, ex);
            }
        });
    }

    private static final class Selector extends ProxySelector {
        private final ProxySelector next;

        Selector(final ProxySelector next) {
            this.next = next;
        }

        @Override
        public List<Proxy> select(final URI uri) {
            try {
                check(uri.getHost());
            } catch (final IOException ex) {
                throw Selector.<RuntimeException>unchecked(ex); // every caller is inside a connect that throws IOException anyway
            }
            return this.next == null ? List.of(Proxy.NO_PROXY) : this.next.select(uri);
        }

        @Override
        public void connectFailed(final URI uri, final SocketAddress address, final IOException ex) {
            if (this.next != null) {
                this.next.connectFailed(uri, address, ex);
            }
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> T unchecked(final Throwable ex) throws T {
            throw (T) ex;
        }
    }
}
