package com.shotzok.discord;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;

/** One configurable visual language for commands, cases and status messages. */
final class DiscordRenderer {
    private static final Pattern PLACEHOLDER = Pattern.compile("%([a-z_]+)%");
    private final DiscordConfig config;
    DiscordRenderer(DiscordConfig config) { this.config = config; }
    MessageEmbed embed(String kind, Map<String, String> values) {
        String root = "embeds." + kind;
        String title = clip(render(config.text(root + ".title"), values), 256);
        String description = clip(render(config.text(root + ".description"), values), 3000);
        var builder = new EmbedBuilder().setTitle(title.isBlank() ? "ShotSurvival" : title)
                .setColor(config.colour("style.colour")).setTimestamp(Instant.now());
        if (!description.isBlank()) builder.setDescription(description);
        String footer = clip(render(config.text("style.footer"), values), 256);
        if (!footer.isBlank()) builder.setFooter(footer);
        int budget = 5800 - title.length() - description.length() - footer.length();
        for (String field : config.keys(root + ".fields")) {
            String path = root + ".fields." + field;
            String name = clip(render(config.text(path + ".name"), values), 256);
            String value = clip(render(config.text(path + ".value"), values), Math.min(1024, Math.max(0, budget - name.length())));
            if (name.isBlank() || value.isBlank()) continue;
            builder.addField(name, value, config.bool(path + ".inline")); budget -= name.length() + value.length();
        }
        return builder.build();
    }
    MessageEmbed auctionEmbed(Map<String, String> values, List<Map<String, String>> listings) {
        MessageEmbed base = embed("auction", values);
        // Existing owner templates keep their original text layout until explicitly updated.
        if (!config.contains("embeds.auction.listing")) return base;
        var builder = new EmbedBuilder(base);
        int slots = 25 - base.getFields().size(), budget = Math.max(0, 5800 - base.getLength());
        List<Map<String, String>> visible = listings.stream().limit(slots).toList();
        if (visible.isEmpty()) {
            String name = clip(render(config.text("embeds.auction.empty.name"), values), Math.min(256, budget / 2));
            String value = clip(render(config.text("embeds.auction.empty.value"), values), Math.min(1024, budget - name.length()));
            if (slots > 0 && !name.isBlank() && !value.isBlank()) builder.addField(name, value, false);
        }
        for (int i = 0; i < visible.size(); i++) {
            // Share the remaining budget so one oversized custom item cannot hide all subsequent listings.
            int allowance = budget / (visible.size() - i);
            var row = new HashMap<>(values); row.putAll(visible.get(i));
            String name = clip(render(config.text("embeds.auction.listing.name"), row), Math.min(256, allowance / 2));
            String value = clip(render(config.text("embeds.auction.listing.value"), row), Math.min(1024, allowance - name.length()));
            if (!name.isBlank() && !value.isBlank()) {
                builder.addField(name, value, config.bool("embeds.auction.listing.inline"));
                budget -= name.length() + value.length();
            }
        }
        return builder.build();
    }
    MessageEmbed statusEmbed(Map<String, String> source) {
        var values = new HashMap<>(source);
        String state = values.getOrDefault("state_key", "playable");
        values.put("status_title", config.text("status." + state + ".title", config.text("embeds.server.title")));
        values.put("status_description", config.text("status." + state + ".description", config.text("presence." + state)));
        return new EmbedBuilder(embed(config.contains("embeds.status") ? "status" : "server", values))
                .setColor(config.statusColour(state)).build();
    }
    MessageEmbed caseEmbed(DiscordCase entry) {
        var values = new HashMap<>(entry.values());
        values.put("id", entry.id()); values.put("type", config.text("case-types." + entry.type()));
        values.put("status", config.text("labels.statuses." + entry.status()));
        return new EmbedBuilder(embed("case", values))
                .setColor(config.colour(entry.closed() ? "style.closed-colour" : "style.warning-colour"))
                .build();
    }
    List<ActionRow> caseButtons(DiscordCase entry) {
        List<Button> buttons = new ArrayList<>();
        for (String action : List.of("claim", "investigate", "note", "resolve", "reject", "history", "refresh", "release", "reissue")) {
            if ((action.equals("release") || action.equals("reissue")) && !entry.type().equals("dupe")) continue;
            String label = config.text("labels." + action); if (label.isBlank()) continue;
            String id = "sc:case:" + entry.type() + ":" + entry.id() + ":" + entry.revision() + ":" + action;
            Button button = List.of("release", "reissue", "reject").contains(action) ? Button.danger(id, label) : Button.secondary(id, label);
            if (entry.closed() && List.of("claim", "investigate", "resolve", "reject").contains(action)) button = button.asDisabled();
            buttons.add(button);
        }
        return ActionRow.partitionOf(buttons);
    }
    /**
     * A player's update review. Every player-supplied value goes through
     * {@link #literal}, so the text cannot mention anyone or inject markdown;
     * delivery additionally disables all allowed mentions.
     */
    static MessageEmbed reviewEmbed(com.shotzok.updatebook.UpdateReview review,
                                    com.shotzok.updatebook.UpdateReviewSettings.DiscordTexts texts) {
        String stars = com.shotzok.updatebook.UpdateReviewPolicy.stars(review.rating(), "");
        Map<String, String> values = Map.of("edition", review.edition(), "player", review.playerName(),
                "rating", review.rated() ? texts.ratingFormat().replace("%stars%", stars)
                        .replace("%rating%", Integer.toString(review.rating())) : "", "uuid", review.playerId().toString());
        String title = clip(render(texts.title(), values), 256);
        var builder = new EmbedBuilder().setTitle(title.isBlank() ? clip(texts.fallbackTitle(), 256) : title)
                .setDescription(clip(literal(review.text()), 4000))
                .setColor(texts.colour(review.rating())).setTimestamp(review.createdAt());
        String playerLabel = clip(render(texts.playerLabel(), values), 256);
        String name = clip(literal(review.playerName()), 1024);
        if (!playerLabel.isBlank() && !name.isBlank()) builder.addField(playerLabel, name, true);
        String ratingLabel = clip(render(texts.ratingLabel(), values), 256);
        if (review.rated() && !ratingLabel.isBlank()) builder.addField(ratingLabel, values.get("rating"), true);
        String footer = clip(render(texts.footer(), values), 2048);
        if (!footer.isBlank()) builder.setFooter(footer);
        String avatar = texts.avatarUrl().replace("%uuid%", review.playerId().toString())
                .replace("%player%", java.net.URLEncoder.encode(review.playerName(), java.nio.charset.StandardCharsets.UTF_8));
        if (avatar.startsWith("https://") && avatar.length() <= 2000) {
            try { builder.setThumbnail(avatar); } catch (IllegalArgumentException invalid) { /* No thumbnail. */ }
        }
        return builder.build();
    }
    String message(String key) { return config.text("messages." + key); }
    static String render(String template, Map<String, String> values) {
        var matcher = PLACEHOLDER.matcher(template); var out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(literal(values.getOrDefault(matcher.group(1), ""))));
        matcher.appendTail(out); return out.toString();
    }
    /**
     * Inserts untrusted text into Discord markdown as plain text: no mentions, no inline
     * markdown or masked links, no clickable URLs or invites (a zero-width space breaks
     * Discord's auto-linking) and no line-start block syntax (headings, {@code -#}
     * subtext, lists; quotes are already neutralised by replacing {@code >}).
     */
    static String literal(String value) {
        if (value == null) return "";
        String text = value.replace("\\", "\\\\").replace("@", "@\u200b").replace("*", "\\*")
                .replace("_", "\\_").replace("`", "\\`").replace("~", "\\~").replace("|", "\\|")
                .replace("[", "\\[").replace("]", "\\]").replace("<", "‹").replace(">", "›")
                .replace("\u202e", "").replace("\u202d", "");
        text = URL_SCHEME.matcher(text).replaceAll(":\u200b");
        text = INVITE_HOST.matcher(text).replaceAll("$1\u200b$2");
        text = LINE_START_ORDERED.matcher(text).replaceAll("$1$2\\\\.");
        return LINE_START_BLOCK.matcher(text).replaceAll("$1\\\\$2");
    }
    /** The colon of any "scheme://": Discord auto-links http(s) and several app schemes. */
    private static final Pattern URL_SCHEME = Pattern.compile("(?<=[A-Za-z0-9]):(?=//)");
    /** Invite hosts Discord turns into invite cards even without a scheme. */
    private static final Pattern INVITE_HOST = Pattern.compile(
            "(?i)\\b(discord|discordapp)(\\.(?:gg|com/invite|io|me|link))");
    private static final Pattern LINE_START_ORDERED = Pattern.compile("(?m)^([ \\t]*)(\\d+)\\.(?=[ \\t])");
    private static final Pattern LINE_START_BLOCK = Pattern.compile("(?m)^([ \\t]*)([#+-])");
    static String clip(String value, int max) {
        if (max <= 0) return "";
        if (value.length() <= max) return value;
        int end = max - 1; if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + "…";
    }
}
