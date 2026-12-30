package com.tyrianplugins.tyrian;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** Texts for players, in English or Hungarian. A text that was changed in tyrian.yml is used for everyone. */
public final class Messages {

    private static final YamlConfiguration HUNGARIAN = readHungarian();
    private static volatile String language = "auto";

    private Messages() {
    }

    public static void reload() {
        language = TyrianConfig.mode("language", List.of("auto", "en", "hu"), "auto");
    }

    public static Component get(final Player player, final String key, final TagResolver... values) {
        return parse(text(key, language.equals("hu") || language.equals("auto") && player.locale().getLanguage().equals("hu")), values);
    }

    /** For players who are not in the game yet, so their language is unknown: "auto" shows both. */
    public static Component beforeJoin(final String key, final TagResolver... values) {
        final String english = text(key, false);
        final String hungarian = text(key, true);
        if (!language.equals("auto") || english.equals(hungarian)) {
            return parse(language.equals("hu") ? hungarian : english, values);
        }
        return parse(english, values).append(Component.newline()).append(Component.newline()).append(parse(hungarian, values));
    }

    static String text(final String key, final boolean hungarian) {
        final String path = "messages." + key;
        final String configured = TyrianConfig.string(path);
        return hungarian && configured.equals(TyrianConfig.defaultString(path)) ? HUNGARIAN.getString(key, configured) : configured;
    }

    private static Component parse(final String text, final TagResolver... values) {
        return MiniMessage.miniMessage().deserialize(text, values);
    }

    private static YamlConfiguration readHungarian() {
        final YamlConfiguration texts = new YamlConfiguration();
        try (InputStream in = Messages.class.getResourceAsStream("/tyrian/messages-hu.yml")) {
            texts.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (final IOException | InvalidConfigurationException ex) {
            throw new IllegalStateException("Broken bundled messages-hu.yml", ex);
        }
        return texts;
    }
}
