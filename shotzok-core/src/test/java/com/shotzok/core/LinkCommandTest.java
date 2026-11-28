package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LinkCommandTest {
    @Test
    void resolvesEveryPublicLinkCommand() {
        assertEquals("store", LinkCommand.key("store"));
        assertEquals("discord", LinkCommand.key("discord"));
        assertEquals("website", LinkCommand.key("website"));
        assertEquals("website", LinkCommand.key("WeBsItE"));
    }
}
