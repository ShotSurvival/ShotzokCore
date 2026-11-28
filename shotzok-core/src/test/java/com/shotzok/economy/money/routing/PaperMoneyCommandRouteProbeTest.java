package com.shotzok.economy.money.routing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.junit.jupiter.api.Test;

class PaperMoneyCommandRouteProbeTest {
    @Test
    void lifecycleDispatcherMustBeObservedAndDetectsBrigadierOnlyMoneyRoot() {
        PaperMoneyCommandRouteProbe probe = new PaperMoneyCommandRouteProbe();
        assertFalse(probe.inspect().inspected());

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        probe.observeDispatcher(dispatcher);
        assertTrue(probe.inspect().inspected());
        assertFalse(probe.inspect().moneyCommandRegistered());

        dispatcher.register(LiteralArgumentBuilder.literal("otherplugin:money"));
        assertFalse(probe.inspect().moneyCommandRegistered());
        assertTrue(probe.inspect().externalNamespacedRoutes().contains("otherplugin:money"));

        dispatcher = new CommandDispatcher<>();
        probe.observeDispatcher(dispatcher);
        assertFalse(probe.inspect().moneyCommandRegistered());
        dispatcher.register(LiteralArgumentBuilder.literal("money"));
        assertTrue(probe.inspect().moneyCommandRegistered());
        assertFalse(probe.inspect().shotzokCoreNamespacedRouteRegistered());
        dispatcher.register(LiteralArgumentBuilder.literal("shotzokcore:money"));
        assertTrue(probe.inspect().shotzokCoreNamespacedRouteRegistered());
    }
}
