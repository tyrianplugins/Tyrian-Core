package com.tyrianplugins.tyrian.security;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import com.tyrianplugins.tyrian.TyrianConfig;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.slf4j.Logger;

/** Sends security alerts to the console, to players with {@code tyrian.alerts}, and optionally to Discord. */
public final class Alerts {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Set<String> HOSTS = Set.of("discord.com", "discordapp.com", "canary.discord.com", "ptb.discord.com");
    private static volatile URI webhook;
    private static volatile URI staffWebhook;
    private static HttpClient client;

    private Alerts() {
    }

    public static void reload() {
        webhook = read("security.alerts.discord-webhook");
        final URI staff = read("security.staff-log.discord-webhook");
        staffWebhook = staff != null ? staff : webhook;
    }

    private static URI read(final String path) {
        final String url = TyrianConfig.string(path).trim();
        if (url.isEmpty()) {
            return null;
        }
        try {
            final URI uri = URI.create(url);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null && HOSTS.contains(uri.getHost()) && uri.getPath().startsWith("/api/webhooks/")) {
                return uri;
            }
        } catch (final IllegalArgumentException ignored) {
            // reported below
        }
        LOGGER.warn("{} is not a Discord webhook URL, ignoring it", path); // never log the URL, it is a secret
        return null;
    }

    public static boolean hasWebhook() {
        return webhook != null;
    }

    /** Safe to call before the server exists. */
    public static void send(final String title, final String message) {
        LOGGER.warn("[Security] {}: {}", title, message);
        if (Bukkit.getServer() != null && Bukkit.isPrimaryThread()) {
            final Component line = Component.text("[Security] " + title + ": ", NamedTextColor.RED).append(Component.text(message, NamedTextColor.GRAY));
            Bukkit.getOnlinePlayers().stream().filter(player -> player.hasPermission("tyrian.alerts")).forEach(player -> player.sendMessage(line));
        }
        post(webhook, title, message);
    }

    /** Commands of the staff, already collected for a few seconds. */
    public static void staff(final List<String> lines) {
        post(staffWebhook, "Staff commands", String.join("\n", lines));
    }

    private static void post(final URI target, final String title, final String message) {
        if (target == null) {
            return;
        }
        final HttpRequest request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(payload(title, message))).build();
        client().sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, error) -> {
            if (error != null || response.statusCode() >= 300) {
                LOGGER.warn("Discord alert failed ({})", error != null ? error.getClass().getSimpleName() : "HTTP " + response.statusCode());
            }
        });
    }

    private static final long REPEAT_MILLIS = 60_000;
    private static final java.util.Map<String, Long> LAST = new java.util.concurrent.ConcurrentHashMap<>();

    /** Like send, but the same alert at most once per minute. A plugin that retries every tick must not flood Discord. */
    static void limited(final String title, final String message) {
        final long now = System.currentTimeMillis();
        final Long last = LAST.get(title + message);
        if (last == null || now - last > REPEAT_MILLIS) {
            if (LAST.size() > 1000) {
                LAST.clear();
            }
            LAST.put(title + message, now);
            send(title, message);
        }
    }

    static String payload(final String title, final String message) {
        final JsonObject embed = new JsonObject();
        embed.addProperty("title", cut(title, 250));
        embed.addProperty("description", cut(message, 3500));
        embed.addProperty("color", 0xD03050);
        final JsonArray embeds = new JsonArray();
        embeds.add(embed);
        final JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray()); // jar and player names must not be able to ping anyone
        final JsonObject root = new JsonObject();
        root.addProperty("username", "Tyrian");
        root.add("embeds", embeds);
        root.add("allowed_mentions", mentions);
        return root.toString();
    }

    private static String cut(final String text, final int max) {
        return text.length() <= max ? text : text.substring(0, max - 3) + "...";
    }

    private static synchronized HttpClient client() {
        if (client == null) {
            client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(5)).build();
        }
        return client;
    }
}
