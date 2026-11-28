package com.shotzok.vanish;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class VanishSuggestionFilterTest {
    @Test
    void removesVanishedPlayersCaseInsensitively() {
        List<String> filtered = VanishSuggestionFilter.filter(
                List.of("VisiblePlayer", "HiddenPlayer", "hiddenplayer", "reload"),
                Set.of("hiddenplayer"));

        assertEquals(List.of("VisiblePlayer", "reload"), filtered);
    }

    @Test
    void removesQuotedPlayerSuggestions() {
        List<String> filtered = VanishSuggestionFilter.filter(
                List.of("\"HiddenPlayer\"", "VisiblePlayer"),
                Set.of("hiddenplayer"));

        assertEquals(List.of("VisiblePlayer"), filtered);
    }
}
