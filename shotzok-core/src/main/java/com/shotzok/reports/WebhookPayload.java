package com.shotzok.reports;

final class WebhookPayload {
    private WebhookPayload() {
    }

    static String content(SubmissionRecord record) {
        StringBuilder text = new StringBuilder();
        text.append("**").append(record.type() == SubmissionType.REPORT ? "New Player Report" : "New Bug Report")
                .append(" — `").append(record.id()).append("`**\n")
                .append("**Category:** ").append(clean(record.categoryName(), 80)).append("\n")
                .append("**Reporter:** ").append(clean(record.reporterName(), 32))
                .append(" (`").append(record.reporterId()).append("`)\n");
        if (record.targetId() != null) {
            text.append("**Reported player:** ").append(clean(record.targetName(), 32))
                    .append(" (`").append(record.targetId()).append("`)\n");
        }
        if (record.discordMessage() == null) {
            text.append("**Location:** `").append(clean(record.world(), 64)).append(" ")
                    .append(record.x()).append(" ").append(record.y()).append(" ").append(record.z()).append("`\n");
        } else {
            text.append("**Discord author:** ").append(clean(record.discordMessage().authorName(), 80))
                    .append(" (`").append(record.discordMessage().authorDiscordId()).append("`)\n")
                    .append("**Message:** ").append(record.discordMessage().jumpUrl()).append("\n")
                    .append("**At report time:** ").append(clean(record.discordMessage().excerpt(), 500)).append("\n");
        }
        text.append("**Details:** ").append(clean(record.details(), 700));
        if (record.evidence() != null && !record.evidence().isBlank()) {
            text.append("\n**Evidence:** ").append(link(record.evidence(), 300));
        }
        return text.substring(0, Math.min(text.length(), 1_800));
    }

    static String json(String content) {
        return "{\"content\":\"" + escapeJson(content) + "\",\"allowed_mentions\":{\"parse\":[]}}";
    }

    /**
     * Player text made inert for Discord. Mentions are already disabled by
     * {@code allowed_mentions}; the zero-width space is belt and braces. Markdown is escaped
     * so a report cannot render a masked link ({@code [safe](https://evil)}), emphasis,
     * spoilers, strikethrough, or a heading/quote/subtext line. The value is truncated
     * before escaping so a cut can never leave a dangling backslash.
     */
    static String clean(String input, int maxLength) {
        String raw = input == null ? "" : input.trim();
        if (raw.isBlank()) raw = "No extra details provided.";
        raw = raw.substring(0, Math.min(raw.length(), maxLength));
        return escapeMarkdown(raw.replace("@", "@​").replace("`", "'"));
    }

    /**
     * Evidence is a URL. Backslash escapes would corrupt it, so a single-token http(s) URL is
     * sent as an angle-bracket autolink instead: Discord treats everything inside as the
     * link, so {@code [text](url)} or emphasis in it cannot render. Anything else is cleaned
     * as ordinary text.
     */
    static String link(String input, int maxLength) {
        String raw = input == null ? "" : input.trim();
        raw = raw.substring(0, Math.min(raw.length(), maxLength));
        if (raw.matches("(?i)https?://\\S+")) {
            return "<" + raw.replace("<", "%3C").replace(">", "%3E").replace("`", "%60") + ">";
        }
        return clean(raw, maxLength);
    }

    static String escapeMarkdown(String input) {
        StringBuilder escaped = new StringBuilder(input.length() + 16);
        boolean lineStart = true;
        for (int index = 0; index < input.length(); index++) {
            char character = input.charAt(index);
            switch (character) {
                case '\\', '*', '_', '~', '|', '[', ']', '(', ')' -> escaped.append('\\').append(character);
                case '>', '#', '-' -> {
                    if (lineStart) escaped.append('\\');
                    escaped.append(character);
                }
                default -> escaped.append(character);
            }
            if (character == '\n') {
                lineStart = true;
            } else if (!Character.isWhitespace(character)) {
                lineStart = false;
            }
        }
        return escaped.toString();
    }

    static String escapeJson(String input) {
        StringBuilder escaped = new StringBuilder();
        for (int index = 0; index < input.length(); index++) {
            char character = input.charAt(index);
            switch (character) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) escaped.append(String.format("\\u%04x", (int) character));
                    else escaped.append(character);
                }
            }
        }
        return escaped.toString();
    }
}
