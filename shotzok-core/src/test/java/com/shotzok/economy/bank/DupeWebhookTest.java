package com.shotzok.economy.bank;

import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class DupeWebhookTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }
    @Test void caseEmbedHasStatusValueNamesEvidenceCommandAndTimestamp() throws Exception {
        var config = BankConfig.read(BankConfigTest.defaults()); var entry = entry("OPEN");
        var embed = config.webhook().render(entry, values());
        assertEquals("Cash Review · Case #42", embed.title());
        assertEquals(0xED4245, embed.color()); assertEquals(entry.updatedAtMillis(), embed.timestamp().toEpochMilli());
        assertEquals(8, embed.fields().size());
        assertEquals("$22000", embed.fields().get(1).value());
        assertEquals("ExamplePlayer, ExampleReviewer", embed.fields().get(3).value());
        assertEquals("`/dupe view 42`", embed.fields().getLast().value());
        assertFalse(embed.json().contains(entry.serial().toString()));
        assertTrue(embed.json().contains("\"allowed_mentions\":{\"parse\":[]}"));
        var parsed = new org.bukkit.configuration.file.YamlConfiguration(); parsed.loadFromString(embed.json());
        assertEquals(1, parsed.getList("embeds").size());
        assertEquals(0x57F287, config.webhook().render(entry("RESOLVED"), values()).color());
    }
    @Test void evidenceCannotPingForgeFieldsOrInjectTemplatePlaceholdersAndLongCasesStayValid() throws Exception {
        var config = BankConfig.read(BankConfigTest.defaults()); var values = new HashMap<>(values());
        values.put("evidence", "@everyone **resolved** `x` <@123> %reviewer% \"\\\n" + "🚀".repeat(5000));
        var embed = config.webhook().render(entry("OPEN"), values); String json = embed.json();
        assertFalse(json.contains("@everyone")); assertTrue(json.contains("@\u200Beveryone"));
        assertTrue(embed.fields().get(5).value().contains("\\*\\*resolved\\*\\*"));
        assertTrue(embed.fields().get(5).value().contains("%reviewer%"));
        assertTrue(embed.fields().get(5).value().length() <= 512);
        var parsed = new org.bukkit.configuration.file.YamlConfiguration(); parsed.loadFromString(json);
        assertEquals(1, parsed.getList("embeds").size());
    }
    @Test void legacyOwnerWebhooksKeepTheirExplicitPlainTextAndInvalidFieldsRejectReload() throws Exception {
        var old = BankConfigTest.defaults(); old.set("webhook.embed", null); assertNull(BankConfig.read(old).webhook());
        var removed = BankConfigTest.defaults(); removed.set("webhook.embed.fields.status.value", null);
        assertThrows(java.io.IOException.class, () -> BankConfig.read(removed));
    }
    private static DupeCase entry(String status) {
        return new DupeCase(42, UUID.randomUUID(), 2_200_000, status, "system", 1_789_759_800_000L, true, "Test update");
    }
    private static Map<String, String> values() {
        return Map.of("case", "42", "status", "Open", "value", "$22000", "players", "ExamplePlayer, ExampleReviewer",
                "reviewer", "Unassigned", "hold", "Frozen for review", "reason", "The same cash was found more than once.",
                "evidence", "Simultaneous copies in ExamplePlayer's inventory", "detail", "Awaiting staff review");
    }
}
