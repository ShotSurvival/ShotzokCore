package com.shotzok.updatebook;

import static com.shotzok.configdesign.NeutralDefaults.forwardPort;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.OwnerConfigProfile;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/** Release gate for the shipped update-book.yml template. */
class UpdateBookCanonicalConfigTest {
    private static final String SHA256 =
            "B8D5F7437E19027537AF79F649314AEC155C18590D0F45533409485AD6CC984C";

    @Test
    void shippedTemplateMatchesImmutableSourceAndBundledResource() throws Exception {
        byte[] fixture;
        try (InputStream source = getClass().getResourceAsStream(
                "/config-design/update-book/source/update-book.yml.gz")) {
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
        byte[] shipped = forwardPort("update-book.yml", fixture);
        assertArrayEquals(shipped,
                Files.readAllBytes(root.resolve("production-configs/update-book.yml")));
        assertArrayEquals(shipped, Files.readAllBytes(
                root.resolve("shotzok-core/src/main/resources/update-book.yml")));
    }

    @Test
    void shippedTemplateStaysDisabledAndProtectsOnlyTheOwnerBook() throws Exception {
        String raw = UpdateBookSettingsTest.shippedRaw();

        assertTrue(raw.contains("\nenabled: false\n"),
                "nothing may pop up until the owner writes notes and enables it");
        assertTrue(raw.contains("# OWNER-MANAGED BOOK"));
        assertEquals(List.of("book"), OwnerConfigProfile.UPDATE_BOOK.ownerManagedSections());
    }
}
