package com.shotzok.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class ConfiguredLoreTest {
    @Test
    void omitsEmptyEntriesButPreservesIntentionalSeparator() {
        assertEquals(
                List.of(" ", "&7Value"),
                ConfiguredLore.visibleLines(List.of("", " ", "&7Value")));
    }

    @Test
    void emptyListMeansNoCustomLore() {
        assertEquals(List.of(), ConfiguredLore.renderItems(List.of(), Map.of()));
    }

    @Test
    void rendersPlaceholdersLiterally() {
        var rendered = ConfiguredLore.renderItems(
                List.of("&7Owner: &f%owner%"),
                Map.of("owner", "<red>&cInjected</red>"));
        assertEquals(
                "Owner: <red>&cInjected</red>",
                PlainTextComponentSerializer.plainText().serialize(rendered.getFirst()));
    }
}
