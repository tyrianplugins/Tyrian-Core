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
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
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

    private static final Pattern NUMBERS = Pattern.compile("[0-9.]+");
    private static final Path KNOWN = Path.of(".tyrian-firewall-hosts");
    private static final int MAX_HOSTS = 500;
    private static final String RULES = "security.firewall.plugin-rules";

    /** One host of one plugin. */
    public static final class Contact {
        private volatile boolean blocked;
        private volatile boolean thisRun;
        private final AtomicInteger count = new AtomicInteger();

        public boolean blocked() {
            return this.blocked;
        }

        public int count() {
            return this.count.get();
        }
    }

    record Rule(String plugin, boolean allow, String host) {
        /** "MyPlugin allow example.com" */
        static Rule parse(final String line) {
            final String[] parts = line.trim().split("\\s+");
            return parts.length == 3 && (parts[1].equalsIgnoreCase("allow") || parts[1].equalsIgnoreCase("block"))
                ? new Rule(parts[0], parts[1].equalsIgnoreCase("allow"), normalize(parts[2])) : null;
        }

        boolean applies(final String name, final String target) {
            return this.plugin.equalsIgnoreCase(name) && (this.host.equals("*") || matches(target, List.of(this.host)));
        }
    }

    private static final Map<String, Map<String, Contact>> SEEN = new ConcurrentHashMap<>();
    private static final Set<String> LISTENING = ConcurrentHashMap.newKeySet();
    private static volatile List<Rule> rules = List.of();
    private static volatile boolean unsaved;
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
        final List<Rule> parsed = new ArrayList<>();
        for (final String line : TyrianConfig.list(RULES)) {
            final Rule rule = Rule.parse(line);
            if (rule == null) {
                LOGGER.warn("Ignoring firewall rule '{}'. It has to look like: MyPlugin allow example.com", line);
            } else {
                parsed.add(rule);
            }
        }
        rules = List.copyOf(parsed);
        hideServerIp = TyrianConfig.bool("security.firewall.block-server-ip-lookup");
    }

    /** Second net under the bytecode hooks: Java asks this for every java.net connection, also from libraries and reflection. */
    static synchronized void install() {
        if (!installed) {
            installed = true;
            loadKnown();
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
        final boolean rawAddress = NUMBERS.matcher(host).matches() || host.contains(":");
        final boolean block = decide(plugin, host, contained, malware, lookup);
        final Map<String, Contact> hosts = SEEN.computeIfAbsent(plugin, name -> new ConcurrentHashMap<>());
        if (hosts.size() >= MAX_HOSTS && !hosts.containsKey(host)) {
            hosts.keySet().stream().findAny().ifPresent(hosts::remove);
        }
        final Contact contact = hosts.computeIfAbsent(host, name -> new Contact());
        contact.blocked = block;
        contact.count.incrementAndGet();
        final boolean first = !contact.thisRun;
        contact.thisRun = true;
        unsaved = true;
        if (first) {
            write(plugin, host, block);
            if (malware) {
                Alerts.send("Blocked plugin", plugin + " tried to contact " + host + ", an address used by known malware");
            } else if (lookup) {
                Alerts.send("Blocked plugin", plugin + " tried to look up the server's own IP address through " + host);
            } else if (block) {
                LOGGER.warn("[Firewall] Blocked {} -> {}", plugin, host);
            } else if (rawAddress) {
                Alerts.send("Unusual connection", plugin + " connects to the bare address " + host + ". Normal plugins use names. To block it: tyrian firewall block " + plugin + " " + host);
            } else {
                LOGGER.info("[Firewall] {} -> {}", plugin, host);
            }
        }
        if (rawAddress && !block) {
            Containment.report(plugin, Containment.Evidence.BARE_ADDRESS);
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

    /** The most specific answer wins: dangers, then rules for this plugin, then the lists for everyone. */
    private static boolean decide(final String plugin, final String host, final boolean contained, final boolean malware, final boolean lookup) {
        if (contained || malware) {
            return true;
        }
        final List<Rule> own = rules.stream().filter(rule -> rule.applies(plugin, host)).toList();
        if (!own.isEmpty()) {
            // "allow example.com" is an exception to "block *", whatever the order.
            return own.stream().filter(rule -> !rule.host.equals("*")).findFirst().map(rule -> !rule.allow).orElseGet(() -> !own.getFirst().allow);
        }
        return lookup || matches(host, blocked) || "block".equals(mode) && !matches(host, allowed);
    }

    /** Names can carry stolen data even without a connection, so looking one up counts as contacting it. */
    static void checkLookup(final String host) throws UnknownHostException {
        if (host == null || NUMBERS.matcher(host).matches() || host.contains(":")) {
            return; // only converts text to an address
        }
        try {
            check(host);
        } catch (final IOException ex) {
            throw new UnknownHostException(ex.getMessage());
        }
    }

    /** UDP is used by voice chat and status queries with players' own addresses, so it is only cut for contained plugins. */
    static void checkContained() throws IOException {
        final String plugin = OpGuard.callingPlugin();
        if (plugin != null && Containment.contained(plugin)) {
            throw new ConnectException("Blocked by the Tyrian firewall");
        }
    }

    static void listening() {
        final String plugin = OpGuard.callingPlugin();
        if (plugin != null && LISTENING.add(plugin)) {
            LOGGER.info("[Firewall] {} opens a network port of its own", plugin);
        }
    }

    static boolean isListening(final String plugin) {
        return LISTENING.contains(plugin);
    }

    // ---- rules by command ----

    /** Replaces an older rule for the same plugin and host. */
    public static void addRule(final String plugin, final boolean allow, final String host) {
        final String name = normalize(host);
        final List<String> lines = new ArrayList<>(TyrianConfig.list(RULES));
        lines.removeIf(line -> {
            final Rule rule = Rule.parse(line);
            return rule != null && rule.plugin.equalsIgnoreCase(plugin) && rule.host.equals(name);
        });
        lines.add(plugin + (allow ? " allow " : " block ") + name);
        TyrianConfig.set(RULES, lines);
        TyrianConfig.save();
        reload();
    }

    /** Allows what every plugin has contacted so far and blocks everything new. Returns the number of new rules. */
    public static int lock() {
        int added = 0;
        final List<String> lines = new ArrayList<>(TyrianConfig.list(RULES));
        for (final Map.Entry<String, Map<String, Contact>> entry : connections().entrySet()) {
            for (final Map.Entry<String, Contact> host : entry.getValue().entrySet()) {
                if (!host.getValue().blocked && !matches(host.getKey(), allowed) && rules.stream().noneMatch(rule -> rule.applies(entry.getKey(), host.getKey()))) {
                    lines.add(entry.getKey() + " allow " + host.getKey());
                    added++;
                }
            }
        }
        TyrianConfig.set(RULES, lines);
        TyrianConfig.set("security.firewall.mode", "block");
        TyrianConfig.save();
        reload();
        return added;
    }

    // ---- memory over restarts ----

    private static void loadKnown() {
        try {
            if (Files.exists(KNOWN)) {
                for (final String line : Files.readAllLines(KNOWN)) {
                    final String[] parts = line.split("\t");
                    if (parts.length == 4) {
                        final Contact contact = new Contact();
                        contact.blocked = Boolean.parseBoolean(parts[2]);
                        contact.count.set(Integer.parseInt(parts[3]));
                        SEEN.computeIfAbsent(parts[0], name -> new ConcurrentHashMap<>()).put(parts[1], contact);
                    }
                }
            }
        } catch (final IOException | NumberFormatException ex) {
            LOGGER.warn("Could not read {}", KNOWN, ex);
        }
    }

    public static void save(final boolean now) {
        if (!unsaved) {
            return;
        }
        unsaved = false;
        final List<String> lines = new ArrayList<>();
        connections().forEach((plugin, hosts) -> hosts.forEach((host, contact) -> lines.add(String.join("\t", plugin, host, String.valueOf(contact.blocked), String.valueOf(contact.count())))));
        final Runnable write = () -> {
            try {
                Files.write(KNOWN, lines);
            } catch (final IOException ex) {
                LOGGER.warn("Could not write {}", KNOWN, ex);
            }
        };
        if (now) {
            write.run();
        } else {
            WRITER.execute(write);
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
        if (!host.contains(":") && !NUMBERS.matcher(host).matches()) {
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

    public static Map<String, Map<String, Contact>> connections() {
        final Map<String, Map<String, Contact>> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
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
