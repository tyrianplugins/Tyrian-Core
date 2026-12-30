package com.tyrianplugins.tyrian.gameplay;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import com.tyrianplugins.tyrian.TyrianConfig;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;

public final class CombatTag implements Listener, Runnable {

    private static boolean enabled;
    private static long duration;
    private static boolean killOnLogout;
    private static List<String> blocked = List.of();

    private final Map<UUID, Long> taggedUntil = new HashMap<>();

    public static void reload() {
        enabled = TyrianConfig.bool("gameplay.combat-tag.enabled");
        duration = TyrianConfig.integer("gameplay.combat-tag.seconds", 1, 3600) * 1000L;
        killOnLogout = TyrianConfig.bool("gameplay.combat-tag.kill-on-logout");
        blocked = TyrianConfig.names("gameplay.combat-tag.blocked-commands");
    }

    private boolean tagged(final Player player) {
        final Long until = this.taggedUntil.get(player.getUniqueId());
        return enabled && until != null && until > System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(final EntityDamageByEntityEvent event) {
        if (!enabled || !(event.getEntity() instanceof final Player victim)) {
            return;
        }
        final Object source = event.getDamager() instanceof final Projectile projectile ? projectile.getShooter() : event.getDamager();
        if (source instanceof final Player attacker && !attacker.equals(victim)) {
            final long until = System.currentTimeMillis() + duration;
            this.taggedUntil.put(attacker.getUniqueId(), until);
            this.taggedUntil.put(victim.getUniqueId(), until);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        if (!this.tagged(event.getPlayer()) || event.getPlayer().hasPermission("tyrian.combat.bypass")) {
            return;
        }
        String label = event.getMessage().substring(1).trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        label = label.substring(label.indexOf(':') + 1);
        if (blocked.contains(label)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.combat-command-blocked")));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(final PlayerQuitEvent event) {
        final Player player = event.getPlayer();
        // Only a deliberate disconnect counts. Kicks, timeouts and a stopping server are not the player's choice.
        if (killOnLogout && this.tagged(player) && event.getReason() == PlayerQuitEvent.QuitReason.DISCONNECTED
            && !Bukkit.isStopping() && !player.isDead() && !player.hasPermission("tyrian.combat.bypass")) {
            player.setHealth(0);
        }
        this.taggedUntil.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(final PlayerDeathEvent event) {
        this.taggedUntil.remove(event.getEntity().getUniqueId());
    }

    /** Once per second: action bar countdown. */
    @Override
    public void run() {
        if (this.taggedUntil.isEmpty()) {
            return;
        }
        if (!enabled) {
            this.taggedUntil.clear();
            return;
        }
        final long now = System.currentTimeMillis();
        for (final Iterator<Map.Entry<UUID, Long>> it = this.taggedUntil.entrySet().iterator(); it.hasNext(); ) {
            final Map.Entry<UUID, Long> entry = it.next();
            final Player player = Bukkit.getPlayer(entry.getKey());
            final long left = entry.getValue() - now;
            if (left <= 0 || player == null) {
                it.remove();
            }
            if (player != null) {
                player.sendActionBar(left <= 0
                    ? MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.combat-over"))
                    : MiniMessage.miniMessage().deserialize(TyrianConfig.string("messages.combat-tagged"),
                        Placeholder.unparsed("seconds", String.valueOf((left + 999) / 1000))));
            }
        }
    }
}
