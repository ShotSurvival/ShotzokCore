package com.shotzok.core;

final class CommandSuggestionArguments {
    private CommandSuggestionArguments() {
    }

    static String[] normalize(String[] arguments) {
        return arguments == null || arguments.length == 0 ? new String[]{""} : arguments;
    }
}
