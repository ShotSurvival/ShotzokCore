package com.shotzok.modpanel.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.modpanel.sign.SignModerationFilter.Action;
import com.shotzok.modpanel.sign.SignModerationFilter.Detection;
import com.shotzok.modpanel.sign.SignModerationFilter.Rule;
import java.util.List;
import org.junit.jupiter.api.Test;

class SignModerationFilterTest {
    private static final Rule RACISM = new Rule(
            "racism", true, 300, Detection.TERMS, Action.BAN,
            "Racism", List.of("nigger", "nigga"));
    private static final Rule ADVERTISING = new Rule(
            "advertising", true, 100, Detection.ADVERTISING, Action.MUTE,
            "Advertising", List.of());
    private static final Rule INAPPROPRIATE = new Rule(
            "inappropriate-content", true, 150, Detection.TERMS, Action.MUTE,
            "Inappropriate-Content",
            List.of("porn", "sex", "cum", "fuck", "rape"));
    private static final Rule PROHIBITED = new Rule(
            "prohibited-references", true, 175, Detection.TERMS, Action.MUTE,
            "Prohibited-Reference",
            List.of("hitler", "hitlr", "epstein", "diddy", "p diddy"));

    @Test
    void removesConfiguredWordWithoutRemovingTheRestOfTheLine() {
        SignModerationFilter.Result result = filter(RACISM).filter(
                "hello nigger friend");

        assertTrue(result.matched());
        assertEquals("hello friend", result.filteredText());
        assertEquals(List.of(RACISM), result.triggeredRules());
    }

    @Test
    void catchesCaseSpacingLeetspeakAccentsAndLookalikes() {
        SignModerationFilter filter = filter(RACISM);

        assertTrue(filter.filter("N ! G G 3 R").matched());
        assertTrue(filter.filter("NIGGA").matched());
        assertTrue(filter.filter("nіggеr").matched());
    }

    @Test
    void wordBoundariesPreventEmbeddedFalsePositives() {
        SignModerationFilter filter = filter(RACISM);

        assertFalse(filter.filter("snigger").matched());
        assertFalse(filter.filter("nigeria").matched());
    }

    @Test
    void catchesConfiguredInappropriateNamesAndObfuscation() {
        SignModerationFilter filter = filter(INAPPROPRIATE);

        assertTrue(filter.filter("porn").matched());
        assertTrue(filter.filter("sex").matched());
        assertTrue(filter.filter("c u m").matched());
        assertTrue(filter.filter("F*U*C*K").matched());
        assertTrue(filter.filter("rape").matched());
        assertFalse(filter.filter("Sussex").matched());
    }

    @Test
    void catchesConfiguredProhibitedReferencesAndLeetspeak() {
        SignModerationFilter filter = filter(PROHIBITED);

        assertTrue(filter.filter("H1TL3R").matched());
        assertTrue(filter.filter("hitlr").matched());
        assertTrue(filter.filter("Epstein").matched());
        assertTrue(filter.filter("P. Diddy").matched());
        assertFalse(filter.filter("diddly").matched());
    }

    @Test
    void findsUrlsDomainsObfuscatedDomainsEmailAndValidServerAddresses() {
        SignModerationFilter filter = filter(ADVERTISING);

        assertTrue(filter.filter("https://example.com/invite").matched());
        assertTrue(filter.filter("join example dot gg").matched());
        assertTrue(filter.filter("mail me@example.net").matched());
        assertTrue(filter.filter("join 192.168.1.20:25565").matched());
        assertFalse(filter.filter("version 999.999.999.999").matched());
    }

    @Test
    void ordinarySentencePunctuationIsNotAdvertising() {
        SignModerationFilter filter = filter(ADVERTISING);

        for (String sentence : List.of(
                "Keep out. Thanks", "Welcome. Enjoy", "Mr. Bob", "Welcome. Be nice",
                "Go home. Me too", "No. It is mine", "Shop. Open now", "Dr. Who",
                "polka dot dress", "red dot sight", "Hi . Bye", "The end.")) {
            assertFalse(filter.filter(sentence).matched(), sentence);
        }
    }

    @Test
    void obfuscatedHostsWithRealTldsAreStillAdvertising() {
        SignModerationFilter filter = filter(ADVERTISING);

        for (String advert : List.of(
                "evil[dot]net", "evil (dot) fun", "join evil dot com", "evilmc dot club",
                "play . evil . net", "evilmc . com", "evilmc. gg", "EVILMC . NET",
                "evil.net", "play.evilmc.fun", "www.evil.example")) {
            assertTrue(filter.filter(advert).matched(), advert);
        }
    }

    @Test
    void spacedDotsAroundOwnerAllowedHostsAreNotCensored() {
        SignModerationFilter filter = new SignModerationFilter(
                List.of(ADVERTISING), "", List.of("shotsurvival.net"));

        assertFalse(filter.filter("shotsurvival . net").matched());
        assertFalse(filter.filter("shotsurvival dot net").matched());
        assertTrue(filter.filter("othersmp . net").matched());
    }

    @Test
    void ownerAllowlistCoversHostAndItsSubdomains() {
        SignModerationFilter filter = new SignModerationFilter(
                List.of(ADVERTISING), "", List.of("shotsurvival.net"));

        assertFalse(filter.filter("https://shotsurvival.net/store").matched());
        assertFalse(filter.filter("play.shotsurvival.net").matched());
        assertFalse(filter.filter("support@shotsurvival.net").matched());
        assertTrue(filter.filter("other.example.com").matched());
    }

    @Test
    void highestPriorityTriggeredRuleComesFirstAndAllSpansAreRemoved() {
        SignModerationFilter filter = new SignModerationFilter(
                List.of(ADVERTISING, RACISM), "", List.of());

        SignModerationFilter.Result result = filter.filter(
                "nigger example.com");

        assertEquals("", result.filteredText());
        assertEquals(List.of(RACISM, ADVERTISING), result.triggeredRules());
    }

    @Test
    void replacementIsOwnerConfigurable() {
        SignModerationFilter filter = new SignModerationFilter(
                List.of(RACISM), "***", List.of());

        assertEquals("hello ***", filter.filter("hello nigga").filteredText());
    }

    private static SignModerationFilter filter(Rule... rules) {
        return new SignModerationFilter(List.of(rules), "", List.of());
    }
}
