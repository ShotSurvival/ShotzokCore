package com.shotzok.economy.money.routing;

import com.mojang.brigadier.CommandDispatcher;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Captures Paper's lifecycle-owned Brigadier dispatcher at the monitor phase.
 * Bukkit's legacy CommandMap does not contain every command registered through
 * LifecycleEvents.COMMANDS.
 */
public final class PaperMoneyCommandRouteProbe {
    private volatile CommandDispatcher<CommandSourceStack> dispatcher;
    private volatile String captureFailure = "Paper's command lifecycle has not been observed.";

    public void observe(Commands commands) {
        Objects.requireNonNull(commands, "commands");
        try {
            observeDispatcher(commands.getDispatcher());
        } catch (RuntimeException | LinkageError exception) {
            dispatcher = null;
            captureFailure = safeFailure(exception);
        }
    }

    void observeDispatcher(CommandDispatcher<CommandSourceStack> observedDispatcher) {
        dispatcher = Objects.requireNonNull(observedDispatcher, "observedDispatcher");
        captureFailure = "";
    }

    ProbeResult inspect() {
        CommandDispatcher<CommandSourceStack> current = dispatcher;
        if (current == null) {
            return new ProbeResult(false, false, false, Set.of(), captureFailure);
        }
        try {
            Set<String> routes = current.getRoot().getChildren().stream()
                    .map(node -> node.getName().toLowerCase(java.util.Locale.ROOT))
                    .filter(label -> label.equals("money") || label.endsWith(":money"))
                    .collect(Collectors.toUnmodifiableSet());
            Set<String> external = routes.stream()
                    .filter(label -> label.endsWith(":money"))
                    .filter(label -> !label.equals("shotzokcore:money"))
                    .collect(Collectors.toUnmodifiableSet());
            return new ProbeResult(
                    true,
                    routes.contains("money"),
                    routes.contains("shotzokcore:money"),
                    external,
                    "");
        } catch (RuntimeException | LinkageError exception) {
            return new ProbeResult(false, false, false, Set.of(), safeFailure(exception));
        }
    }

    private String safeFailure(Throwable throwable) {
        String message = throwable.getMessage();
        String value = message == null || message.isBlank()
                ? throwable.getClass().getSimpleName()
                : message;
        String safe = value.replaceAll("[^A-Za-z0-9_.:$ -]", "?");
        return safe.length() > 160 ? safe.substring(0, 160) : safe;
    }

    record ProbeResult(
            boolean inspected,
            boolean moneyCommandRegistered,
            boolean shotzokCoreNamespacedRouteRegistered,
            Set<String> externalNamespacedRoutes,
            String failure
    ) {
    }
}
