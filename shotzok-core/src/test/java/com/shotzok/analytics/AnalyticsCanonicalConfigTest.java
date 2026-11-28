package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.OwnerConfigProfile;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/** Release gate for the shipped analytics.yml template. */
class AnalyticsCanonicalConfigTest {
    private static final String SHA256 =
            "5FA3796483F6536331FEB4FD2C224C024C34BCA479D16A6E8C8003D487A12B36";

    @Test
    void shippedTemplateMatchesImmutableSourceAndBundledResource() throws Exception {
        byte[] fixture;
        try (InputStream source = getClass().getResourceAsStream(
                "/config-design/analytics/source/analytics.yml.gz")) {
            assertNotNull(source);
            try (GZIPInputStream gzip = new GZIPInputStream(source)) {
                fixture = gzip.readAllBytes();
            }
        }
        assertEquals(SHA256, HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(fixture)));
        Path root = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(root.resolve("production-configs"))) {
            root = root.getParent();
        }
        byte[] production = Files.readAllBytes(root.resolve("production-configs/analytics.yml"));
        assertArrayEquals(production, Files.readAllBytes(root.resolve("shotzok-core/src/main/resources/analytics.yml")));
        // The dashboard is an additive root; every pre-existing byte is still pinned to the immutable source.
        String raw = new String(production, StandardCharsets.UTF_8);
        String addition = "\n# ------------------------------------------------------------\n# DETAILED DASHBOARD\n";
        int offset = raw.indexOf(addition);
        assertTrue(offset > 0, "additive dashboard section exists");
        assertArrayEquals(fixture, raw.substring(0, offset).getBytes(StandardCharsets.UTF_8));
        var source = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                new java.io.StringReader(new String(fixture, StandardCharsets.UTF_8)));
        var shipped = AnalyticsSettingsTest.shippedYaml();
        shipped.set("dashboard", null);
        assertEquals(source.saveToString(), shipped.saveToString());
    }

    @Test
    void shippedTemplateIsStaffOnlyPrivateAndProtectsOnlyTheFeatureList() throws Exception {
        String raw = Files.readString(Path.of("src/main/resources/analytics.yml"), StandardCharsets.UTF_8);
        assertFalse(raw.contains("\r"), "LF only");
        assertTrue(raw.contains("No IP addresses and no chat are stored."));
        assertTrue(raw.contains("# OWNER-MANAGED FEATURE LIST"));
        assertEquals(List.of("feature-usage.features"), OwnerConfigProfile.ANALYTICS.ownerManagedSections());
        assertTrue(AnalyticsSettingsTest.shipped().enabled(), "collection starts so reports have history");
    }
}
