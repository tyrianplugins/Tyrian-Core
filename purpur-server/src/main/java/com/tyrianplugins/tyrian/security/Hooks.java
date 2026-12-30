package com.tyrianplugins.tyrian.security;

import com.destroystokyo.paper.network.NetworkClient;
import com.destroystokyo.paper.network.StatusClient;
import io.papermc.paper.connection.PlayerConnection;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketAddress;
import java.net.URL;
import java.net.URLConnection;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerPreLoginEvent;
import org.bukkit.event.server.ServerListPingEvent;

/**
 * Plugin code calls these methods instead of the originals, see {@link PluginTransformer}.
 * Each one checks the calling plugin and then does exactly what the original does.
 */
@SuppressWarnings({"deprecation", "unused"})
public final class Hooks {

    private static final String PLAYER = "org/bukkit/entity/Player";
    private static final String LOGIN = "org/bukkit/event/player/PlayerLoginEvent";
    private static final String PRE_LOGIN = "org/bukkit/event/player/AsyncPlayerPreLoginEvent";

    private Hooks() {
    }

    // ---- player and server addresses ----

    @Hook(owner = {PLAYER, "com/destroystokyo/paper/network/NetworkClient", "com/destroystokyo/paper/network/StatusClient"}, name = "getAddress")
    public static InetSocketAddress address(final Object self) {
        return IpPrivacy.mask(self instanceof final Player player ? player.getAddress() : ((NetworkClient) self).getAddress());
    }

    @Hook(owner = PLAYER + "$Spigot", name = "getRawAddress")
    public static InetSocketAddress rawAddress(final Player.Spigot self) {
        return IpPrivacy.mask(self.getRawAddress());
    }

    @Hook(owner = {"io/papermc/paper/connection/PlayerConnection", "io/papermc/paper/connection/PlayerCommonConnection", "io/papermc/paper/connection/PlayerGameConnection",
        "io/papermc/paper/connection/PlayerConfigurationConnection", "io/papermc/paper/connection/PlayerLoginConnection"}, name = "getAddress")
    public static SocketAddress connectionAddress(final PlayerConnection self) {
        return self.getAddress() instanceof final InetSocketAddress address ? IpPrivacy.mask(address) : self.getAddress();
    }

    @Hook(owner = {"io/papermc/paper/connection/PlayerConnection", "io/papermc/paper/connection/PlayerCommonConnection", "io/papermc/paper/connection/PlayerGameConnection",
        "io/papermc/paper/connection/PlayerConfigurationConnection", "io/papermc/paper/connection/PlayerLoginConnection"}, name = "getClientAddress")
    public static InetSocketAddress connectionClientAddress(final PlayerConnection self) {
        return IpPrivacy.mask(self.getClientAddress());
    }

    @Hook(owner = {LOGIN, PRE_LOGIN, "org/bukkit/event/player/PlayerPreLoginEvent", "org/bukkit/event/server/ServerListPingEvent", "com/destroystokyo/paper/event/server/PaperServerListPingEvent"}, name = "getAddress")
    public static InetAddress eventAddress(final Object self) {
        return IpPrivacy.mask(switch (self) {
            case final PlayerLoginEvent event -> event.getAddress();
            case final AsyncPlayerPreLoginEvent event -> event.getAddress();
            case final PlayerPreLoginEvent event -> event.getAddress();
            default -> ((ServerListPingEvent) self).getAddress();
        });
    }

    @Hook(owner = LOGIN, name = "getRealAddress")
    public static InetAddress loginRealAddress(final PlayerLoginEvent self) {
        return IpPrivacy.mask(self.getRealAddress());
    }

    @Hook(owner = PRE_LOGIN, name = "getRawAddress")
    public static InetAddress preLoginRawAddress(final AsyncPlayerPreLoginEvent self) {
        return IpPrivacy.mask(self.getRawAddress());
    }

    @Hook(owner = "org/bukkit/Server", name = "getIp")
    public static String serverIp(final Server self) {
        return IpPrivacy.mayRead() ? self.getIp() : "";
    }

    @Hook(owner = "org/bukkit/Bukkit", name = "getIp", isStatic = true)
    public static String bukkitIp() {
        return IpPrivacy.mayRead() ? Bukkit.getIp() : "";
    }

    // ---- network ----

    @Hook(owner = "java/net/URL", name = "openConnection")
    public static URLConnection openConnection(final URL self) throws IOException {
        Firewall.check(self);
        return self.openConnection();
    }

    @Hook(owner = "java/net/URL", name = "openConnection")
    public static URLConnection openConnection(final URL self, final Proxy proxy) throws IOException {
        Firewall.check(self);
        return self.openConnection(proxy);
    }

    @Hook(owner = "java/net/URL", name = "openStream")
    public static InputStream openStream(final URL self) throws IOException {
        Firewall.check(self);
        return self.openStream();
    }

    @Hook(owner = "java/net/http/HttpClient", name = "send")
    public static <T> HttpResponse<T> send(final HttpClient self, final HttpRequest request, final HttpResponse.BodyHandler<T> handler) throws IOException, InterruptedException {
        Firewall.check(request.uri().getHost());
        return self.send(request, handler);
    }

    @Hook(owner = "java/net/http/HttpClient", name = "sendAsync")
    public static <T> CompletableFuture<HttpResponse<T>> sendAsync(final HttpClient self, final HttpRequest request, final HttpResponse.BodyHandler<T> handler) {
        try {
            Firewall.check(request.uri().getHost());
        } catch (final IOException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        return self.sendAsync(request, handler);
    }

    @Hook(owner = "java/net/http/HttpClient", name = "sendAsync")
    public static <T> CompletableFuture<HttpResponse<T>> sendAsync(final HttpClient self, final HttpRequest request, final HttpResponse.BodyHandler<T> handler, final HttpResponse.PushPromiseHandler<T> push) {
        try {
            Firewall.check(request.uri().getHost());
        } catch (final IOException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        return self.sendAsync(request, handler, push);
    }

    @Hook(owner = "java/nio/channels/SocketChannel", name = "connect")
    public static boolean connect(final SocketChannel self, final SocketAddress address) throws IOException {
        Firewall.check(address);
        return self.connect(address);
    }

    @Hook(owner = "java/nio/channels/SocketChannel", name = "open", isStatic = true)
    public static SocketChannel open(final SocketAddress address) throws IOException {
        Firewall.check(address);
        return SocketChannel.open(address);
    }

    @Hook(owner = "java/nio/channels/AsynchronousSocketChannel", name = "connect")
    public static Future<Void> connect(final AsynchronousSocketChannel self, final SocketAddress address) {
        try {
            Firewall.check(address);
        } catch (final IOException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        return self.connect(address);
    }

    @Hook(owner = "java/nio/channels/AsynchronousSocketChannel", name = "connect")
    public static <A> void connect(final AsynchronousSocketChannel self, final SocketAddress address, final A attachment, final CompletionHandler<Void, ? super A> handler) {
        try {
            Firewall.check(address);
        } catch (final IOException ex) {
            handler.failed(ex, attachment);
            return;
        }
        self.connect(address, attachment, handler);
    }

    @Hook(owner = "java/net/InetAddress", name = "getByName", isStatic = true)
    public static InetAddress getByName(final String host) throws UnknownHostException {
        Firewall.checkLookup(host);
        return InetAddress.getByName(host);
    }

    @Hook(owner = "java/net/InetAddress", name = "getAllByName", isStatic = true)
    public static InetAddress[] getAllByName(final String host) throws UnknownHostException {
        Firewall.checkLookup(host);
        return InetAddress.getAllByName(host);
    }

    @Hook(owner = "java/net/DatagramSocket", name = "send")
    public static void send(final DatagramSocket self, final DatagramPacket packet) throws IOException {
        Firewall.checkContained();
        self.send(packet);
    }

    @Hook(owner = "java/nio/channels/DatagramChannel", name = "send")
    public static int send(final DatagramChannel self, final ByteBuffer data, final SocketAddress target) throws IOException {
        Firewall.checkContained();
        return self.send(data, target);
    }

    /** Placed in front of everything that opens a port. */
    public static void listening() {
        Firewall.listening();
    }

    // ---- system processes ----

    @Hook(owner = "java/lang/ProcessBuilder", name = "start")
    public static Process start(final ProcessBuilder self) throws IOException {
        ProcessGuard.check(self.command());
        return self.start();
    }

    @Hook(owner = "java/lang/Runtime", name = "exec")
    public static Process exec(final Runtime self, final String command) throws IOException {
        ProcessGuard.check(command);
        return self.exec(command);
    }

    @Hook(owner = "java/lang/Runtime", name = "exec")
    public static Process exec(final Runtime self, final String[] command) throws IOException {
        ProcessGuard.check(java.util.Arrays.asList(command));
        return self.exec(command);
    }

    @Hook(owner = "java/lang/Runtime", name = "exec")
    public static Process exec(final Runtime self, final String command, final String[] environment) throws IOException {
        ProcessGuard.check(command);
        return self.exec(command, environment);
    }

    @Hook(owner = "java/lang/Runtime", name = "exec")
    public static Process exec(final Runtime self, final String[] command, final String[] environment) throws IOException {
        ProcessGuard.check(java.util.Arrays.asList(command));
        return self.exec(command, environment);
    }

    @Hook(owner = "java/lang/Runtime", name = "exec")
    public static Process exec(final Runtime self, final String command, final String[] environment, final File directory) throws IOException {
        ProcessGuard.check(command);
        return self.exec(command, environment, directory);
    }

    @Hook(owner = "java/lang/Runtime", name = "exec")
    public static Process exec(final Runtime self, final String[] command, final String[] environment, final File directory) throws IOException {
        ProcessGuard.check(java.util.Arrays.asList(command));
        return self.exec(command, environment, directory);
    }
}
