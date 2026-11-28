package com.shotzok.afk;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.StaffSecurityConfigValidation;
import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Imports AFK settings once; legacy config and account data are never rewritten. */
final class AfkConfigMigration {
    private AfkConfigMigration() { }

    static void importLegacy(Path directory) throws IOException {
        Path target = directory.resolve("afk-rewards.yml");
        Path legacy = directory.resolve("alt-manager.yml");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                || !Files.exists(legacy, LinkOption.NOFOLLOW_LINKS)) return;
        YamlConfiguration source = StrictYamlConfigLoader.load(legacy).yaml();
        if (source.contains("messages") && !source.isConfigurationSection("messages")) {
            throw new IOException("Legacy AFK messages must be a YAML mapping.");
        }
        YamlConfiguration result = new YamlConfiguration();
        result.set("config-version", 1);
        for (String root : List.of("enabled", "rewards", "areas")) copy(source, result, root);
        ConfigurationSection messages = source.getConfigurationSection("messages");
        if (messages != null) {
            for (String key : messages.getKeys(false)) {
                if (key.startsWith("area-") || List.of("prefix", "player-only", "no-permission", "unavailable").contains(key)) {
                    copy(source, result, "messages." + key);
                }
            }
        }
        replaceOldDefault(result, "player-only", "&cOnly players can use the Alt Manager", "&cOnly players can create AFK areas");
        replaceOldDefault(result, "unavailable", "&cThe Alt Manager is temporarily unavailable", "&cAFK rewards are unavailable");
        StaffSecurityConfigValidation.afkRewards(result);
        AfkAreaConfig.load(result);
        String raw = "# AFK rewards imported from the preserved alt-manager.yml.\n"
                + "# Each account now receives its own rewards.\n" + result.saveToString();
        AtomicConfigWriter.write(target, raw.getBytes(StandardCharsets.UTF_8));
        if (!StrictYamlConfigLoader.load(target).raw().equals(raw)) {
            throw new IOException("AFK config import did not verify.");
        }
    }

    private static void replaceOldDefault(YamlConfiguration yaml, String key, String before, String after) {
        if (before.equals(yaml.getString("messages." + key))) yaml.set("messages." + key, after);
    }

    private static void copy(YamlConfiguration source, YamlConfiguration target, String path) {
        if (!source.contains(path)) return;
        ConfigurationSection section = source.getConfigurationSection(path);
        if (section == null) {
            target.set(path, source.get(path));
        } else {
            target.createSection(path);
            for (String key : section.getKeys(false)) copy(source, target, path + "." + key);
        }
    }
}
