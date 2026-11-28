package com.shotzok.economy.bank;

import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;

/** Converts audit identity fields at the UI boundary. Persistent records keep stable UUIDs. */
final class DupePresentation {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final Function<String, String> text;
    DupePresentation(Function<String, String> text) { this.text = text; }
    String actor(String value) {
        if (value == null || value.isBlank()) return text.apply("unassigned");
        if (value.equals("system") || value.equals("console")) return text.apply(value);
        return readable(value);
    }
    String readable(String value) {
        if (value == null) return "";
        value = value.replaceAll(", operation=[0-9a-fA-F-]{36}", "");
        value = locations(value);
        return replaceIdentities(value, id -> {
            var world = Bukkit.getWorld(id); if (world != null) return world.getName();
            var online = Bukkit.getPlayer(id); if (online != null) return online.getName();
            var offline = Bukkit.getOfflinePlayer(id);
            return offline == null || offline.getName() == null ? text.apply("unknown-player") : offline.getName();
        });
    }
    private String locations(String value) {
        String uuid = "([0-9a-fA-F-]{36})";
        for (String kind : List.of("player", "ender", "cursor", "container", "item")) {
            String suffix = switch (kind) { case "player", "ender" -> ":([0-9]+)"; case "container" -> ":(-?[0-9]+):(-?[0-9]+):(-?[0-9]+):([0-9]+)"; default -> ""; };
            var matcher = Pattern.compile(kind + ":" + uuid + suffix).matcher(value); StringBuilder result = new StringBuilder();
            while (matcher.find()) {
                String replacement = text.apply("location-" + kind).replace("%name%", matcher.group(1));
                if (kind.equals("player") || kind.equals("ender")) replacement = replacement.replace("%slot%", "" + (Integer.parseInt(matcher.group(2)) + 1));
                if (kind.equals("container")) replacement = replacement.replace("%x%", matcher.group(2)).replace("%y%", matcher.group(3)).replace("%z%", matcher.group(4)).replace("%slot%", "" + (Integer.parseInt(matcher.group(5)) + 1));
                matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(result); value = result.toString();
        }
        return value;
    }
    static String replaceIdentities(String value, Function<UUID, String> lookup) {
        var matcher = UUID_TEXT.matcher(value); StringBuilder result = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(lookup.apply(UUID.fromString(matcher.group()))));
        matcher.appendTail(result); return result.toString();
    }
    String players(String evidence) {
        Set<String> names = new LinkedHashSet<>(); var matcher = UUID_TEXT.matcher(evidence);
        while (matcher.find()) {
            UUID id = UUID.fromString(matcher.group()); if (Bukkit.getWorld(id) != null) continue;
            var player = Bukkit.getPlayer(id); var offline = player == null ? Bukkit.getOfflinePlayer(id) : player;
            if (offline != null && offline.getName() != null) names.add(offline.getName());
        }
        return names.isEmpty() ? text.apply("unknown-player") : String.join(", ", names);
    }
    static List<String> wrap(String text, int width) {
        List<String> lines = new ArrayList<>(); StringBuilder line = new StringBuilder();
        for (String word : text.replace('\n', ' ').split("\\s+")) {
            while (word.length() > width) {
                if (!line.isEmpty()) { lines.add(line.toString()); line.setLength(0); }
                lines.add(word.substring(0, width)); word = word.substring(width);
            }
            if (line.length() + word.length() + 1 > width) { lines.add(line.toString()); line.setLength(0); }
            if (!line.isEmpty()) line.append(' '); line.append(word);
        }
        if (!line.isEmpty()) lines.add(line.toString()); return lines;
    }
}
