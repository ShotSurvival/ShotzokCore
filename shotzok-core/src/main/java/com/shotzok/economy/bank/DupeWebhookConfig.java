package com.shotzok.economy.bank;

import com.shotzok.reports.WebhookEmbed;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import org.bukkit.configuration.file.YamlConfiguration;

/** Owner templates, with bounded, literal case values for Discord rather than Minecraft formatting. */
record DupeWebhookConfig(String title, String description, String footer, Map<String, Integer> colors, List<Field> fields) {
    private static final Pattern PLACEHOLDER = Pattern.compile("%([a-z-]+)%");
    record Field(String name, String value, boolean inline) { }

    static DupeWebhookConfig read(YamlConfiguration yaml) throws IOException {
        String root = "webhook.embed";
        if (!yaml.contains(root)) return null; // Existing owner files keep their explicit plain-text template.
        if (!yaml.isBoolean(root + ".enabled")) throw new IOException("Expected webhook.embed.enabled boolean");
        Map<String, Integer> colors = new LinkedHashMap<>();
        for (String status : List.of("OPEN", "INVESTIGATING", "RESOLVED", "DISMISSED")) {
            String color = text(yaml, root + ".colors." + status);
            if (!color.matches("#[0-9a-fA-F]{6}")) throw new IOException("Expected Discord #RRGGBB color");
            colors.put(status, Integer.parseInt(color.substring(1), 16));
        }
        var section = yaml.getConfigurationSection(root + ".fields");
        if (section == null || section.getKeys(false).isEmpty() || section.getKeys(false).size() > 9)
            throw new IOException("Discord case embed needs 1..9 fields");
        List<Field> fields = new ArrayList<>();
        for (String key : section.getKeys(false)) {
            String path = root + ".fields." + key;
            if (!yaml.isBoolean(path + ".inline")) throw new IOException("Expected embed field inline boolean");
            fields.add(new Field(text(yaml, path + ".name"), text(yaml, path + ".value"), yaml.getBoolean(path + ".inline")));
        }
        var result = new DupeWebhookConfig(text(yaml, root + ".title"), text(yaml, root + ".description"),
                text(yaml, root + ".footer"), Map.copyOf(colors), List.copyOf(fields));
        return yaml.getBoolean(root + ".enabled") ? result : null;
    }

    WebhookEmbed render(DupeCase entry, Map<String, String> values) {
        var rendered = fields.stream().map(field -> new WebhookEmbed.Field(
                render(field.name(), values, 64), render(field.value(), values, 512), field.inline())).toList();
        return new WebhookEmbed(render(title, values, 128), render(description, values, 256),
                colors.getOrDefault(entry.status(), colors.get("OPEN")), Instant.ofEpochMilli(entry.updatedAtMillis()),
                render(footer, values, 128), rendered);
    }
    private static String render(String template, Map<String, String> values, int maximum) {
        var matcher = PLACEHOLDER.matcher(template); StringBuilder out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(literal(values.getOrDefault(matcher.group(1), "—"))));
        matcher.appendTail(out);
        String result = out.toString().replace("@", "@\u200B").strip();
        if (result.isBlank()) result = "—";
        if (result.length() <= maximum) return result;
        int end = maximum - 1;
        if (Character.isHighSurrogate(result.charAt(end - 1))) end--;
        return result.substring(0, end) + "…";
    }
    private static String literal(String value) {
        StringBuilder result = new StringBuilder();
        for (char c : Objects.requireNonNullElse(value, "").toCharArray()) {
            if ("\\`*_~|<>[]()".indexOf(c) >= 0) result.append('\\');
            if (c >= 0x20 || c == '\n' || c == '\t') result.append(c);
        }
        return result.toString();
    }
    private static String text(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path) || yaml.getString(path).isBlank()) throw new IOException("Expected Discord template: " + path);
        return yaml.getString(path);
    }
}
