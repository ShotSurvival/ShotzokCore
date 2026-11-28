package com.shotzok.advancementxp.text;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class Messages {
    private FileConfiguration messages;
    private String prefix;

    public Messages(JavaPlugin plugin) {
        reload(plugin);
    }

    public Messages(File file) {
        reload(file);
    }

    public Messages(FileConfiguration messages) {
        reload(messages);
    }

    public void reload(JavaPlugin plugin) {
        reload(new File(plugin.getDataFolder(), "messages.yml"));
    }

    public void reload(File file) {
        reload(YamlConfiguration.loadConfiguration(file));
    }

    public void reload(FileConfiguration messages) {
        this.messages = messages;
        this.prefix = messages.getString("prefix", "");
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, Map.of());
    }

    public void send(CommandSender sender, String key, Map<String, String> replacements) {
        if (messages.isList(key)) {
            for (String line : messages.getStringList(key)) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                sender.sendMessage(Text.component(replace(line, replacements)));
            }
            return;
        }
        String raw = messages.getString(key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(Text.component(replace(raw, replacements)));
    }

    public void sendActionBar(Player player, String key, Map<String, String> replacements) {
        String raw = messages.getString(key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        player.sendActionBar(Text.component(replace(raw, replacements)));
    }

    public List<String> list(String key, Map<String, String> replacements) {
        return messages.getStringList(key).stream()
                .map(line -> replace(line, replacements))
                .filter(line -> !line.isBlank())
                .toList();
    }

    public String raw(String key, Map<String, String> replacements) {
        return replace(messages.getString(key, ""), replacements);
    }

    public Map<String, String> replacements(Object... pairs) {
        Map<String, String> values = new HashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            values.put(String.valueOf(pairs[index]), String.valueOf(pairs[index + 1]));
        }
        return values;
    }

    private String replace(String input, Map<String, String> replacements) {
        String output = (input == null ? "" : input).replace("%prefix%", prefix);
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }
}
