package com.shotzok.reports;

import java.time.Instant;
import java.util.*;

/** A single Discord rich embed with validated API limits and no mention permissions. */
public record WebhookEmbed(String title, String description, int color, Instant timestamp,
                           String footer, List<Field> fields) {
    public WebhookEmbed {
        require(title, 256); require(description, 4096); require(footer, 2048);
        Objects.requireNonNull(timestamp); fields = List.copyOf(fields);
        if (title.isBlank() || color < 0 || color > 0xFFFFFF || fields.size() > 25)
            throw new IllegalArgumentException("Invalid Discord embed");
        int length = title.length() + description.length() + footer.length();
        for (Field field : fields) length += field.name().length() + field.value().length();
        if (length > 6000) throw new IllegalArgumentException("Discord embed exceeds 6000 characters");
    }
    public record Field(String name, String value, boolean inline) {
        public Field {
            require(name, 256); require(value, 1024);
            if (name.isBlank() || value.isBlank()) throw new IllegalArgumentException("Empty Discord field");
        }
    }
    public String json() {
        var json = new StringBuilder("{\"allowed_mentions\":{\"parse\":[]},\"embeds\":[{");
        json.append("\"title\":").append(quoted(title)).append(",\"description\":").append(quoted(description))
                .append(",\"color\":").append(color).append(",\"timestamp\":").append(quoted(timestamp.toString()));
        if (!footer.isBlank()) json.append(",\"footer\":{\"text\":").append(quoted(footer)).append('}');
        json.append(",\"fields\":[");
        for (int i = 0; i < fields.size(); i++) {
            Field field = fields.get(i); if (i > 0) json.append(',');
            json.append("{\"name\":").append(quoted(field.name())).append(",\"value\":").append(quoted(field.value()))
                    .append(",\"inline\":").append(field.inline()).append('}');
        }
        return json.append("]}]}").toString();
    }
    private static String quoted(String text) { return "\"" + WebhookPayload.escapeJson(text) + "\""; }
    private static void require(String value, int maximum) {
        if (value == null || value.length() > maximum) throw new IllegalArgumentException("Invalid Discord text length");
    }
}
