package com.tyrianplugins.tyrian.antibot;

import com.tyrianplugins.tyrian.Messages;
import com.tyrianplugins.tyrian.TyrianConfig;
import com.tyrianplugins.tyrian.security.Alerts;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

/** For bots that got in anyway: new players cannot advertise, and not say the same thing together. */
public final class SpamGuard implements Listener {

    private static final long NEW = 60 * 60_000L;
    private static final long WINDOW = 60_000L;
    private static final int SENDERS = 3;
    private static final Pattern LINK = Pattern.compile("(?i)https?://|discord\\.gg|\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b|\\b[a-z0-9-]{3,}\\s?(?:\\.|\\(dot\\))\\s?(?:com|net|org|gg|xyz|eu|hu|de|ru|me|io|fun|pro|club|online|site|shop|top|host)\\b");
    private static final Set<String> PRIVATE = Set.of("msg", "tell", "w", "whisper", "m", "pm", "me", "say", "r", "reply", "mail");

    private record Said(long time, Set<UUID> senders) {
    }

    private static volatile boolean enabled;
    private static volatile long linksAfter;

    private final Map<String, Said> said = new LinkedHashMap<>();

    public static void reload() {
        enabled = TyrianConfig.bool("antibot.enabled") && TyrianConfig.bool("antibot.chat.enabled");
        linksAfter = TyrianConfig.integer("antibot.chat.links-after-minutes", 0, 60) * 60_000L;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onChat(final AsyncChatEvent event) {
        this.check(event.getPlayer(), PlainTextComponentSerializer.plainText().serialize(event.message()), event);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        final String[] parts = event.getMessage().substring(1).trim().split("\\s+", 3);
        final String label = parts[0].toLowerCase(Locale.ROOT);
        if (parts.length == 3 && PRIVATE.contains(label.substring(label.indexOf(':') + 1))) {
            this.check(event.getPlayer(), parts[2], event);
        }
    }

    private void check(final Player player, final String text, final Cancellable event) {
        final long now = System.currentTimeMillis();
        final long age = now - player.getFirstPlayed();
        if (!enabled || age > NEW || player.isOp()) {
            return;
        }
        if (age < linksAfter && isLink(text)) {
            event.setCancelled(true);
            player.sendMessage(Messages.get(player, "antibot-links"));
        } else if (this.together(player.getUniqueId(), text, now)) {
            event.setCancelled(true);
            Alerts.send("Chat bots", "Several new players say the same: " + text);
        }
    }

    static boolean isLink(final String text) {
        return LINK.matcher(text).find();
    }

    /** True from the third new player on who says this within a minute. */
    synchronized boolean together(final UUID sender, final String text, final long now) {
        this.said.values().removeIf(old -> now - old.time > WINDOW);
        final String letters = text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}]", ""); // bots add random digits
        if (letters.length() < 10 || this.said.size() > 5000) {
            return false; // "hello" is no spam
        }
        final Set<UUID> senders = this.said.computeIfAbsent(letters, key -> new Said(now, new HashSet<>())).senders;
        senders.add(sender);
        return senders.size() >= SENDERS;
    }
}
