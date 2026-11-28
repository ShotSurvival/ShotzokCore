package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.updatebook.UpdateReviewPolicy.Admission;
import com.shotzok.updatebook.UpdateReviewPolicy.Facts;
import com.shotzok.updatebook.UpdateReviewPolicy.Validation;
import java.io.IOException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UpdateReviewPolicyTest {
    private static final Facts FRESH = new Facts(true, 0, false, 0L);

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void reviewsFollowTheBookUnlessTheOwnerDecouplesThem() throws Exception {
        assertEquals(Admission.DISABLED, UpdateReviewPolicy.admission(settings(false, null), FRESH));
        assertEquals(Admission.ALLOWED, UpdateReviewPolicy.admission(settings(true, null), FRESH));
        assertEquals(Admission.ALLOWED, UpdateReviewPolicy.admission(settings(false,
                yaml -> yaml.set("reviews.require-book-enabled", false)), FRESH));
        assertEquals(Admission.DISABLED, UpdateReviewPolicy.admission(settings(true,
                yaml -> yaml.set("reviews.enabled", false)), FRESH));
    }

    @Test
    void permissionLimitCooldownAndPendingSaveAreEnforced() throws Exception {
        UpdateBookSettings settings = settings(true, null);
        assertEquals(Admission.NO_PERMISSION,
                UpdateReviewPolicy.admission(settings, new Facts(false, 0, false, 0L)));
        assertEquals(Admission.ALREADY_REVIEWED,
                UpdateReviewPolicy.admission(settings, new Facts(true, 1, false, 0L)));
        assertEquals(Admission.BUSY,
                UpdateReviewPolicy.admission(settings, new Facts(true, 0, true, 0L)));
        assertEquals(Admission.COOLDOWN,
                UpdateReviewPolicy.admission(settings, new Facts(true, 0, false, 12L)));

        UpdateBookSettings three = settings(true, yaml -> yaml.set("reviews.max-per-edition", 3));
        assertEquals(Admission.ALLOWED,
                UpdateReviewPolicy.admission(three, new Facts(true, 2, false, 0L)));
        assertEquals(Admission.ALREADY_REVIEWED,
                UpdateReviewPolicy.admission(three, new Facts(true, 3, false, 0L)));
    }

    @Test
    void cleaningStripsFormattingControlsAndBidiButKeepsTheWords() {
        assertEquals("Great update!", UpdateReviewPolicy.clean("  &aGreat &l&#FF00FFupdate§c!  "));
        assertEquals("a\nb\n\nc", UpdateReviewPolicy.clean("a  \r\nb\r\n\r\n\r\n\r\nc"));
        assertEquals("evil", UpdateReviewPolicy.clean("‮ev\u0000il\u0007"));
        assertEquals("", UpdateReviewPolicy.clean(null));
    }

    @Test
    void lengthIsValidatedAfterCleaning() throws Exception {
        UpdateReviewSettings rules = settings(true, null).reviews();
        assertEquals(Validation.TOO_SHORT,
                UpdateReviewPolicy.validate(UpdateReviewPolicy.clean("&a&b&c ok  "), rules));
        assertEquals(Validation.OK, UpdateReviewPolicy.validate("0123456789", rules));
        assertEquals(Validation.OK, UpdateReviewPolicy.validate("x".repeat(500), rules));
        assertEquals(Validation.TOO_LONG, UpdateReviewPolicy.validate("x".repeat(501), rules));
        // Emoji count once, not as two UTF-16 units.
        assertEquals(Validation.TOO_SHORT,
                UpdateReviewPolicy.validate("😀".repeat(9), rules));
    }

    @Test
    void chatLinesMayStartWithARating() {
        assertEquals(new UpdateReviewPolicy.ChatInput(4, "great update"),
                UpdateReviewPolicy.parseChat("4: great update", true));
        assertEquals(new UpdateReviewPolicy.ChatInput(0, "4: great update"),
                UpdateReviewPolicy.parseChat("4: great update", false));
        assertEquals(new UpdateReviewPolicy.ChatInput(0, "6: out of range"),
                UpdateReviewPolicy.parseChat("6: out of range", true));
        assertEquals(new UpdateReviewPolicy.ChatInput(0, "10 out of 10"),
                UpdateReviewPolicy.parseChat("10 out of 10", true));
    }

    @Test
    void ratingsStarsAndExcerpts() {
        assertEquals(5, UpdateReviewPolicy.rating(7.4f));
        assertEquals(1, UpdateReviewPolicy.rating(0f));
        assertEquals(3, UpdateReviewPolicy.rating(3.2f));
        assertEquals(0, UpdateReviewPolicy.rating(null));
        assertEquals("★★★★☆", UpdateReviewPolicy.stars(4, "-"));
        assertEquals("-", UpdateReviewPolicy.stars(0, "-"));
        assertEquals("short one", UpdateReviewPolicy.excerpt("short\none", 60));
        String cut = UpdateReviewPolicy.excerpt("y".repeat(80), 60);
        assertEquals(60, cut.length());
        assertTrue(cut.endsWith("…"));
        assertFalse(cut.contains("\n"));
    }

    @Test
    void linksInvitesAndBlockedWordsAreRefusedWithoutFalsePositives() {
        var rules = UpdateReviewSettings.Moderation.DEFAULTS;
        for (String link : java.util.List.of(
                "join discord.gg/abc now", "discord . gg/abc", "https://example.org", "see HTTP://X.Y",
                "go to www.shop.example", "discordapp.com/invite/xyz", "my site coolserver.net rocks",
                "steam://run/123", "cheap-coins.xyz/buy")) {
            assertEquals(UpdateReviewPolicy.Moderation.LINK, UpdateReviewPolicy.moderate(link, rules), link);
        }
        for (String fine : java.util.List.of(
                "Great update, 10/10!", "the new shop is cool.to be honest I love it",
                "node.js style? no idea", "I like it a lot... really", "gg wp", "e.g. the bank is nice")) {
            assertEquals(UpdateReviewPolicy.Moderation.OK, UpdateReviewPolicy.moderate(fine, rules), fine);
        }
        var off = new UpdateReviewSettings.Moderation(false, true, java.util.List.of("scam", "free money"));
        assertEquals(UpdateReviewPolicy.Moderation.OK, UpdateReviewPolicy.moderate("https://example.org", off));
        assertEquals(UpdateReviewPolicy.Moderation.BLOCKED_WORD, UpdateReviewPolicy.moderate("total SCAM!", off));
        assertEquals(UpdateReviewPolicy.Moderation.BLOCKED_WORD,
                UpdateReviewPolicy.moderate("they give free money away", off));
        assertEquals(UpdateReviewPolicy.Moderation.OK, UpdateReviewPolicy.moderate("scampi for dinner", off),
                "whole words only");
    }

    private static UpdateBookSettings settings(
            boolean enabled,
            java.util.function.Consumer<YamlConfiguration> edit
    ) throws IOException {
        YamlConfiguration yaml = UpdateBookSettingsTest.shipped();
        yaml.set("enabled", enabled);
        if (edit != null) {
            edit.accept(yaml);
        }
        return UpdateBookSettings.decode(yaml);
    }
}
