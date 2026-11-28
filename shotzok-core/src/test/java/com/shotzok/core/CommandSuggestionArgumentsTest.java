package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class CommandSuggestionArgumentsTest {
    @Test
    void convertsPaperEmptyArgumentsToBukkitStyleEmptyFirstArgument() {
        assertArrayEquals(new String[]{""}, CommandSuggestionArguments.normalize(new String[0]));
    }

    @Test
    void preservesExistingSuggestionArguments() {
        String[] arguments = {"tp", "1"};
        assertSame(arguments, CommandSuggestionArguments.normalize(arguments));
    }
}
