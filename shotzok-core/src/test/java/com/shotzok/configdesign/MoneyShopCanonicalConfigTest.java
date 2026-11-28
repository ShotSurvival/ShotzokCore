package com.shotzok.configdesign;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

class MoneyShopCanonicalConfigTest {
    @Test void newOwnerConfigMatchesImmutableSourceAndBundledResource() throws Exception {
        byte[] fixture;
        try (var source = getClass().getResourceAsStream("/config-design/c2/source/money-shop.yml.gz")) {
            assertNotNull(source);
            try (var gzip = new GZIPInputStream(source)) { fixture = gzip.readAllBytes(); }
        }
        assertEquals("4E981020B41C915F3736FE38129DF5D5A92BF5A833F107A6BC31FE467C832F57",
                HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(fixture)));
        Path root = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(root.resolve("production-configs"))) root = root.getParent();
        assertArrayEquals(fixture, Files.readAllBytes(root.resolve("production-configs/money-shop.yml")));
        assertArrayEquals(fixture, Files.readAllBytes(root.resolve("shotzok-core/src/main/resources/money-shop.yml")));
    }
}
