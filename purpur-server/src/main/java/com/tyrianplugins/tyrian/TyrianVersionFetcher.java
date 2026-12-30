package com.tyrianplugins.tyrian;

import com.destroystokyo.paper.util.VersionFetcher;
import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/** Answers /version locally. Purpur's update check would compare our commits with theirs and always fail. */
public final class TyrianVersionFetcher implements VersionFetcher {

    @Override
    public long getCacheTime() {
        return 720000;
    }

    @Override
    public Component getVersionMessage() {
        final ServerBuildInfo info = ServerBuildInfo.buildInfo();
        final String build = info.buildNumber().isPresent() ? "build " + info.buildNumber().getAsInt() : "local build";
        return Component.text("Tyrian " + info.minecraftVersionId() + ", " + build + ", based on Purpur", NamedTextColor.GRAY);
    }
}
