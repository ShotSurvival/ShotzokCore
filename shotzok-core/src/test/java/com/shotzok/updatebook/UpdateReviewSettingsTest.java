package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UpdateReviewSettingsTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void shippedReviewSectionMatchesTheCodeDefaults() throws Exception {
        UpdateReviewSettings reviews = UpdateBookSettings.decode(UpdateBookSettingsTest.shipped())
                .reviews();
        UpdateReviewSettings defaults = UpdateReviewSettings.DEFAULTS;
        assertEquals(defaults.enabled(), reviews.enabled());
        assertEquals(defaults.requireBookEnabled(), reviews.requireBookEnabled());
        assertEquals(defaults.askRating(), reviews.askRating());
        assertEquals(10, reviews.minLength());
        assertEquals(500, reviews.maxLength());
        assertEquals(1, reviews.maxPerEdition());
        assertEquals(60, reviews.cooldownSeconds());
        assertEquals(120, reviews.chatTimeoutSeconds());
        assertEquals(defaults.listPageSize(), reviews.listPageSize());
        assertEquals(defaults.dialog(), reviews.dialog());
        assertEquals(defaults.discord(), reviews.discord());
        assertNotNull(reviews.submittedSound());
    }

    @Test
    void anOwnerFileWithoutReviewsUsesTheDefaults() throws Exception {
        YamlConfiguration yaml = UpdateBookSettingsTest.shipped();
        yaml.set("reviews", null);
        yaml.set("sounds.review-submitted", null);
        UpdateReviewSettings reviews = UpdateBookSettings.decode(yaml).reviews();
        assertEquals(UpdateReviewSettings.DEFAULTS, reviews);
    }

    @Test
    void theShippedBookLinksToTheReviewCommand() throws Exception {
        String raw = UpdateBookSettingsTest.shippedRaw();
        assertTrue(raw.contains("<click:run_command:'/whatsnew review'>"));
        assertTrue(raw.contains("/whatsnew review &7to review it."));
    }

    @Test
    void invalidReviewSettingsRejectTheWholeFile() {
        assertRejected(yaml -> yaml.set("reviews.min-length", 0), "reviews.min-length");
        assertRejected(yaml -> yaml.set("reviews.max-length", 5_000), "reviews.max-length");
        assertRejected(yaml -> {
            yaml.set("reviews.min-length", 300);
            yaml.set("reviews.max-length", 200);
        }, "larger");
        assertRejected(yaml -> yaml.set("reviews.max-per-edition", 0), "max-per-edition");
        assertRejected(yaml -> yaml.set("reviews.ask-rating", "yes"), "ask-rating");
        assertRejected(yaml -> yaml.set("reviews.discord.avatar-url", "http://x/%uuid%"),
                "avatar-url");
        assertRejected(yaml -> yaml.set("reviews.discord.colours.rating-3", "yellow"),
                "rating-3");
        assertRejected(yaml -> yaml.set("reviews.discord.title", ""), "title");
        assertRejected(yaml -> yaml.set("reviews", "on"), "mapping");
    }

    @Test
    void coloursFollowTheRating() throws Exception {
        YamlConfiguration yaml = UpdateBookSettingsTest.shipped();
        yaml.set("reviews.discord.colours.rating-5", "#010203");
        UpdateReviewSettings.DiscordTexts texts = UpdateBookSettings.decode(yaml).reviews().discord();
        assertEquals(0x010203, texts.colour(5));
        assertEquals(0xE74C3C, texts.colour(1));
        assertEquals(0x5865F2, texts.colour(0));
    }

    @Test
    void moderationListMarksAndDiscordFormatsHaveCodeDefaultsAndOwnerOverrides() throws Exception {
        UpdateReviewSettings defaults = UpdateBookSettings.decode(UpdateBookSettingsTest.shipped()).reviews();
        assertEquals(UpdateReviewSettings.Moderation.DEFAULTS, defaults.moderation());
        assertTrue(defaults.moderation().blockLinks());
        assertTrue(defaults.moderation().blockMuted());
        assertEquals(UpdateReviewSettings.ListMarks.DEFAULTS, defaults.listMarks());
        assertEquals("%stars% (%rating%/5)", defaults.discord().ratingFormat());
        assertEquals("Update review", defaults.discord().fallbackTitle());
        assertEquals(256, defaults.chatMaxLength(), "500 configured, a chat line holds 256");

        YamlConfiguration yaml = UpdateBookSettingsTest.shipped();
        yaml.set("reviews.block-links", false);
        yaml.set("reviews.block-muted", false);
        yaml.set("reviews.blocked-words", java.util.List.of("  Grief ", "scam"));
        yaml.set("reviews.list.delivered-mark", "D");
        yaml.set("reviews.list.pending-mark", "P");
        yaml.set("reviews.list.no-rating", "none");
        yaml.set("reviews.discord.rating-format", "%rating% of 5");
        yaml.set("reviews.max-length", 100);
        UpdateReviewSettings owner = UpdateBookSettings.decode(yaml).reviews();
        assertEquals(new UpdateReviewSettings.Moderation(false, false, java.util.List.of("grief", "scam")),
                owner.moderation());
        assertEquals(new UpdateReviewSettings.ListMarks("D", "P", "none"), owner.listMarks());
        assertEquals("%rating% of 5", owner.discord().ratingFormat());
        assertEquals(100, owner.chatMaxLength());

        assertRejected(edit -> edit.set("reviews.blocked-words", "grief"), "blocked-words");
        assertRejected(edit -> edit.set("reviews.blocked-words", java.util.List.of("")), "blocked-words");
        assertRejected(edit -> edit.set("reviews.discord.fallback-title", " "), "fallback-title");
    }

    private static void assertRejected(Consumer<YamlConfiguration> edit, String reason) {
        IOException failure = assertThrows(IOException.class, () -> {
            YamlConfiguration yaml = UpdateBookSettingsTest.shipped();
            edit.accept(yaml);
            UpdateBookSettings.decode(yaml);
        });
        assertTrue(failure.getMessage().contains(reason), failure.getMessage());
    }
}
