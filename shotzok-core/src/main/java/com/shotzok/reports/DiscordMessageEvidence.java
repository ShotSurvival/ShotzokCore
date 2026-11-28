package com.shotzok.reports;

/** Immutable Discord identifiers and the bounded message text visible at submission time. */
record DiscordMessageEvidence(String reporterDiscordId, String authorDiscordId,
                              String authorName, String guildId, String channelId,
                              String messageId, String excerpt) {
    String jumpUrl() {
        return "https://discord.com/channels/" + guildId + "/" + channelId + "/" + messageId;
    }
}
