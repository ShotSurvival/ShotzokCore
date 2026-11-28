package com.shotzok.core.configdesign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ConfigDocumentFormatTest {
    @Test
    void emitsExactHeaderForLfAndCrLf() {
        String lf = ConfigDocumentFormat.header("key shop", "\n");
        String crlf = ConfigDocumentFormat.header("key shop", "\r\n");

        assertEquals(
                "# ============================================================\n"
                        + "# SHOTZOKCORE - KEY SHOP\n"
                        + "# ============================================================\n",
                lf);
        assertEquals(lf, crlf.replace("\r\n", "\n"));
    }

    @Test
    void emitsExactSectionAndRejectsInjectedHeadings() {
        assertEquals(
                "# ------------------------------------------------------------\n"
                        + "# MESSAGES\n"
                        + "# ------------------------------------------------------------\n",
                ConfigDocumentFormat.section("messages", "\n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ConfigDocumentFormat.header("unsafe\nkey: value", "\n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ConfigDocumentFormat.header("safe", "\nowner-key: true\n"));
    }
}
