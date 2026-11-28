package com.shotzok.challenges;

import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import java.io.IOException;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import org.bukkit.command.CommandSender;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** Shared, read-only presentation decoder for the Challenge config. */
public final class ChallengeConfigPresentation {
    private static final List<String> MESSAGE_CONTROLS = List.of(
            "prefix",
            "progress-actionbar-enabled",
            "completion-use-actionbar");

    private ChallengeConfigPresentation() {
    }

    public static void validate(YamlConfiguration yaml) throws IOException {
        validateGui(yaml);
        ConfigurationSection messages =
                yaml.getConfigurationSection("messages");
        if (yaml.contains("messages")) {
            if (messages == null) {
                throw new IOException(
                        "challenges.yml messages must be a mapping.");
            }
            for (String key : messages.getKeys(false)) {
                if (!MESSAGE_CONTROLS.contains(key)) {
                    ConfiguredMessageAdapter.read(
                            yaml,
                            "messages." + key,
                            MessageDelivery.CHAT);
                }
            }
        }

        ConfigurationSection sounds = yaml.getConfigurationSection("sounds");
        if (yaml.contains("sounds")) {
            if (sounds == null) {
                throw new IOException(
                        "challenges.yml sounds must be a mapping.");
            }
            for (String key : sounds.getKeys(false)) {
                ConfiguredSoundAdapter.read(yaml, "sounds." + key);
            }
        }
    }

    private static void validateGui(YamlConfiguration yaml) throws IOException {
        if (yaml.contains("gui.size") && !yaml.isInt("gui.size")) {
            throw new IOException("Challenge GUI size must be an integer.");
        }
        int size = yaml.getInt("gui.size", 27);
        if (size < 9 || size > 54 || size % 9 != 0) {
            throw new IOException(
                    "Challenge GUI size must be a row-aligned size from 9 to 54.");
        }
        if (yaml.contains("gui.challenge-slots")) {
            Object rawSlots = yaml.get("gui.challenge-slots");
            if (!(rawSlots instanceof List<?> slots) || slots.isEmpty()) {
                throw new IOException(
                        "Challenge GUI slots must be a non-empty list.");
            }
            HashSet<Integer> unique = new HashSet<>();
            for (Object raw : slots) {
                if (!(raw instanceof Integer slot)
                        || slot < 0
                        || slot >= size
                        || !unique.add(slot)) {
                    throw new IOException(
                            "Challenge GUI slots must be unique in-range integers.");
                }
            }
        }
        validateOptionalSlot(yaml, "gui.back-slot", size);
        validateOptionalSlot(yaml, "gui.close-slot", size);
        validateItem(yaml, "gui.back-item", true);
        validateItem(yaml, "gui.close-item", true);
        validateItem(yaml, "gui.filler", false);
        for (String path : List.of(
                "admin-menu.info-item",
                "admin-menu.previous-item",
                "admin-menu.next-item",
                "admin-menu.close-item",
                "admin-menu.filler")) {
            validateItem(yaml, path, false);
        }
    }

    private static void validateOptionalSlot(
            YamlConfiguration yaml,
            String path,
            int size
    ) throws IOException {
        if (!yaml.contains(path)) {
            return;
        }
        if (!yaml.isInt(path)) {
            throw new IOException("Challenge GUI slot must be an integer: " + path);
        }
        int slot = yaml.getInt(path);
        if (slot < 0 || slot >= size) {
            throw new IOException("Challenge GUI slot is outside the inventory: " + path);
        }
    }

    private static void validateItem(
            YamlConfiguration yaml,
            String path,
            boolean loreRequired
    ) throws IOException {
        if (!yaml.contains(path)) {
            return;
        }
        if (!yaml.isConfigurationSection(path)
                || !yaml.isString(path + ".material")
                || !yaml.isString(path + ".name")) {
            throw new IOException("Challenge GUI item is malformed: " + path);
        }
        Material material = Material.matchMaterial(
                yaml.getString(path + ".material", ""));
        if (material == null || material.isAir()
                || material.isLegacy() || !material.isItem()) {
            throw new IOException("Challenge GUI material is invalid: " + path);
        }
        if (loreRequired && !yaml.isList(path + ".lore")) {
            throw new IOException("Challenge GUI lore must be a list: " + path);
        }
        if (yaml.contains(path + ".lore")) {
            Object rawLore = yaml.get(path + ".lore");
            if (!(rawLore instanceof List<?> lore)
                    || lore.stream().anyMatch(line -> !(line instanceof String))) {
                throw new IOException(
                        "Challenge GUI lore must contain only text: " + path);
            }
        }
    }

    static Optional<ConfiguredMessage> message(
            YamlConfiguration yaml,
            String key,
            MessageDelivery legacyDelivery
    ) {
        if (yaml == null || key == null || key.isBlank()
                || !yaml.contains("messages." + key)) {
            return Optional.empty();
        }
        try {
            return Optional.of(ConfiguredMessageAdapter.read(
                    yaml,
                    "messages." + key,
                    legacyDelivery));
        } catch (IOException invalidValidatedConfig) {
            throw new IllegalStateException(
                    "Published Challenge message was not validated.",
                    invalidValidatedConfig);
        }
    }

    static void send(
            CommandSender sender,
            ConfiguredMessage message,
            String prefix,
            Map<String, String> replacements
    ) {
        ConfiguredMessage configured = message.prefixed(prefix);
        if (!configured.sendsPacket()) {
            return;
        }
        var rendered = configured.render(replacements);
        if (configured.delivery() == MessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(rendered);
        } else {
            sender.sendMessage(rendered);
        }
    }

    static Optional<ConfiguredSound> sound(
            YamlConfiguration yaml,
            String path
    ) {
        if (yaml == null || path == null || path.isBlank()
                || !yaml.contains(path)) {
            return Optional.empty();
        }
        try {
            return Optional.of(ConfiguredSoundAdapter.read(yaml, path));
        } catch (IOException invalidValidatedConfig) {
            throw new IllegalStateException(
                    "Published Challenge sound was not validated.",
                    invalidValidatedConfig);
        }
    }

    static void play(YamlConfiguration yaml, Player player, String path) {
        sound(yaml, path).ifPresent(configured -> configured.play(player));
    }
}
