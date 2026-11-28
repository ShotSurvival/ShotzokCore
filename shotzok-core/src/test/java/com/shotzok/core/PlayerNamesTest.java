package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PlayerNamesTest {
    @Test
    void javaNamesAreStillAccepted() {
        assertTrue(PlayerNames.valid("NoaxhYT"));
        assertTrue(PlayerNames.valid("a"));
        assertTrue(PlayerNames.valid("_Player_123"));
        assertTrue(PlayerNames.valid("SixteenCharsXXXX"));
    }

    @Test
    void bedrockNamesCarryFloodgatesPrefix() {
        /*
         * The bug this exists for: a Java-only pattern dropped every Bedrock
         * player, so /pay and /bal could not find them and the Auction House
         * showed "Unknown seller" where their name belonged.
         */
        assertTrue(PlayerNames.valid(".noah"));
        // A full-length gamertag still fits with the prefix in front of it.
        assertTrue(PlayerNames.valid(".SixteenCharsXXXX"));
    }

    @Test
    void onlyOneLeadingPrefixIsAllowed() {
        // Exactly one extra character, in exactly one position. Everything
        // else stays as strict as it was.
        assertFalse(PlayerNames.valid("..noah"));
        assertFalse(PlayerNames.valid("no.ah"));
        assertFalse(PlayerNames.valid("noah."));
        assertFalse(PlayerNames.valid("."));
    }

    @Test
    void everythingElseIsStillRefused() {
        assertFalse(PlayerNames.valid(null));
        assertFalse(PlayerNames.valid(""));
        assertFalse(PlayerNames.valid("SeventeenCharsXXX"));
        assertFalse(PlayerNames.valid(".SeventeenCharsXXX"));
        assertFalse(PlayerNames.valid("has space"));
        assertFalse(PlayerNames.valid("drop;table"));
        assertFalse(PlayerNames.valid("&cRed"));
        assertFalse(PlayerNames.valid("player\nname"));
    }

}
