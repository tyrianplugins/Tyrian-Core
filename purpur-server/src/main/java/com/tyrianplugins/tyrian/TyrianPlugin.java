package com.tyrianplugins.tyrian;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginLogger;
import org.purpurmc.purpur.util.MinecraftInternalPlugin;

/** Owner of Tyrian's own listeners and tasks. Never shows up in /plugins. */
public final class TyrianPlugin extends MinecraftInternalPlugin {

    public static final TyrianPlugin INSTANCE = new TyrianPlugin();

    private final PluginDescriptionFile description = new PluginDescriptionFile("Tyrian", "1.0", "tyrian");
    private PluginLogger logger;

    private TyrianPlugin() {
    }

    @Override
    public PluginDescriptionFile getDescription() {
        return this.description;
    }

    @Override
    public io.papermc.paper.plugin.configuration.PluginMeta getPluginMeta() {
        return this.description;
    }

    @Override
    public Server getServer() {
        return Bukkit.getServer();
    }

    @Override
    public synchronized PluginLogger getLogger() {
        if (this.logger == null) {
            this.logger = new PluginLogger(this);
        }
        return this.logger;
    }

    @Override
    public boolean isNaggable() {
        return false;
    }

    @Override
    public void setNaggable(final boolean canNag) {
    }
}
