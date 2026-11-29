package com.shotzok.configdesign;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * The 1.0.1 neutral defaults: shipped configs no longer carry ShotSurvival's
 * name, links or stream. The immutable source fixtures still hold the
 * original text, so canonical tests forward-port a fixture through this one
 * list before comparing it with the shipped config. Every change must still
 * occur in the fixture, so a stale entry fails loudly instead of passing.
 */
public final class NeutralDefaults {
    private static final Map<String, List<String[][]>> CHANGES = Map.ofEntries(
            Map.entry("admin-panel.yml", List.<String[][]>of(
                    change("&cShotzok Stream", "&cStream Live"),
                    change("&#FF00BE[SHOTZOK IS LIVE] &fhttps://www.youtube.com/@shotzok/live",
                            "&#FF00BE[WE ARE LIVE] &fhttps://www.youtube.com/@YourChannel/live"))),
            Map.entry("broadcast.yml", List.<String[][]>of(
                    change("&cShotzok Stream", "&cStream Live"),
                    change("&#FF007A[SHOTZOK IS LIVE!] &fhttps://www.youtube.com/@shotzok/live",
                            "&#FF007A[WE ARE LIVE!] &fhttps://www.youtube.com/@YourChannel/live"))),
            Map.entry("bank.yml", List.<String[][]>of(
                    change("ShotSurvival • Economy review • Updated", "Your Server • Economy review • Updated"))),
            Map.entry("discord.yml", List.<String[][]>of(
                    change("server-address: \"shotsurvival.net\"", "server-address: \"play.example.com\""),
                    change("playable: \"shotsurvival.net\"", "playable: \"play.example.com\""),
                    change("ShotSurvival • %id%", "Your Server • %id%"),
                    change("ShotSurvival is online.", "The server is online."),
                    change("ShotSurvival is undergoing maintenance.", "The server is undergoing maintenance."),
                    change("ShotSurvival is restarting.", "The server is restarting."),
                    change("ShotSurvival is shutting down.", "The server is shutting down."),
                    change("title: \"ShotSurvival\"", "title: \"Your Server\""),
                    change("ShotSurvival • Help", "Your Server • Help"),
                    change("Join: shotsurvival.net", "Join: play.example.com"),
                    change("Use this command in the ShotSurvival Discord server.",
                            "Use this command in the server's Discord."))),
            Map.entry("guide.yml", List.<String[][]>of(
                    change("Read ShotSurvival's rules!", "Read the server rules!",
                            "Read ShotSurvival''s rules!", "Read the server rules!"))),
            Map.entry("homes.yml", List.<String[][]>of(
                    change("https://store.shotsurvival.net", "https://example.com/store"))),
            Map.entry("links.yml", List.<String[][]>of(
                    change("https://store.shotsurvival.net", "https://example.com/store"),
                    change("https://discord.gg/Xwd34CNwQj", "https://discord.gg/your-invite"),
                    change("https://www.shotsurvival.net", "https://example.com"))),
            Map.entry("maintenance.yml", List.<String[][]>of(
                    change("&b&lShotSurvival", "&b&lYour Server"),
                    change("&9[Shot Survival] ", "&9[Server] "),
                    change("&cShotSurvival is now in maintenance", "&cThe server is now in maintenance"))),
            Map.entry("ranks.yml", List.<String[][]>of(
                    change("&7Create content for ShotSurvival", "&7Create content for the server"),
                    change("\"&7ShotSurvival\"", "\"&7this server\"", "'&7ShotSurvival'", "'&7this server'"))),
            Map.entry("settings.yml", List.<String[][]>of(
                    change("&#00CBFFShotSurvival", "&#00CBFFYour Server"))),
            Map.entry("startup-banner.yml", List.<String[][]>of(
                    change("&7              ShotSurvival Runtime Engine", "&7                 Server Runtime Engine"),
                    change("&7  ShotSurvival is now under core control.", "&7  Your server is now under core control."))),
            Map.entry("update-book.yml", List.<String[][]>of(
                    change("ShotSurvival update reviews", "Update reviews"),
                    change("author: \"ShotSurvival\"", "author: \"Your Server\""))));

    private NeutralDefaults() {
    }

    /** The fixture's bytes with the 1.0.1 neutral defaults applied. */
    public static byte[] forwardPort(String name, byte[] fixture) {
        return forwardPort(name, new String(fixture, StandardCharsets.UTF_8))
                .getBytes(StandardCharsets.UTF_8);
    }

    public static String forwardPort(String name, String fixture) {
        String text = fixture;
        for (String[][] change : CHANGES.getOrDefault(name, List.of())) {
            boolean found = false;
            for (String[] form : change) {
                if (text.contains(form[0])) {
                    text = text.replace(form[0], form[1]);
                    found = true;
                }
            }
            if (!found) {
                throw new AssertionError(name + " fixture no longer contains " + change[0][0]);
            }
        }
        return text;
    }

    /**
     * One intended change, as {original, replacement} pairs. A change may list
     * more than one pair when older fixtures quote the same text differently;
     * at least one of them must occur.
     */
    private static String[][] change(String... pairs) {
        String[][] forms = new String[pairs.length / 2][];
        for (int i = 0; i < forms.length; i++) {
            forms[i] = new String[] {pairs[2 * i], pairs[2 * i + 1]};
        }
        return forms;
    }
}
