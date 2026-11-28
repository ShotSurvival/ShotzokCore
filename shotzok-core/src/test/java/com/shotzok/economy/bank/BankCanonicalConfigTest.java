package com.shotzok.economy.bank;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BankCanonicalConfigTest {
    private static final String SHA256 = "7DC08AA2D0DDF2B381F8C79D01A0CAAF076260DB4DC4634EA2FCAE03D023BF8C";
    @Test void shippedBankConfigMatchesImmutableSourceAndBundledBytes() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        if (!Files.isDirectory(root.resolve("production-configs"))) root = root.getParent();
        byte[] production = Files.readAllBytes(root.resolve("production-configs/bank.yml"));
        try (var bundled = getClass().getResourceAsStream("/bank.yml");
             var source = new GZIPInputStream(getClass().getResourceAsStream("/config-design/bank/source/bank.yml.gz"))) {
            assertArrayEquals(production, bundled.readAllBytes());
            // The new optional message does not rewrite the immutable original config fixture.
            String withoutTaxMessage = new String(production, java.nio.charset.StandardCharsets.UTF_8)
                    .replaceAll("(?m)^  tax-reserved:\\n(?:    [^\\n]*\\n)+", "")
                    .replaceAll("(?m)^  # Sales strictly above[^\\n]*\\n  # Players[^\\n]*\\n  sell-payout-threshold:[^\\n]*\\n", "")
                    .replace("    - \"&7Right-click: deposit one bill\"\n", "")
                    .replace("    - \"&7Sneak + right-click: deposit held stack\"\n", "")
                    .replace("  # Visual enchantment shine; no enchantment or cash claim is added or changed.\n  glint: true\n", "");
            assertEquals(new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), withoutTaxMessage);
        }
        assertEquals(SHA256, HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(production)));
        for (byte value : production) assertNotEquals(13, value, "Configs use LF only");
    }
}
